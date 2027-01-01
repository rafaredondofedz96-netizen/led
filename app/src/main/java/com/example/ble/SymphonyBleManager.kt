package com.example.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.core.DiagnosticLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class BleConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    DISCOVERING,
    CONNECTED,
}

data class ScannedBleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val isLikelyLedController: Boolean,
)

data class ConnectedDeviceInfo(
    val address: String,
    val name: String,
    val status: BleConnectionStatus,
    val activeCharUuid: String? = null,
    val detectedProfile: ProtocolProfile = ProtocolProfile.LEDCAR_01,
    val lastTxHex: String? = null,
)

data class BleUiState(
    val isBluetoothSupported: Boolean = true,
    val isBluetoothEnabled: Boolean = true,
    val isScanning: Boolean = false,
    val devicesByAddress: Map<String, ConnectedDeviceInfo> = emptyMap(),
    val selectedProfile: ProtocolProfile = ProtocolProfile.AUTO,
    val discoveredDevices: List<ScannedBleDevice> = emptyList(),
    val lastTxHex: String = "--",
    val lastWriteLatencyMs: Long = 0L,
    val statusMessage: String? = null,
) {
    val connectedDevices: List<ConnectedDeviceInfo>
        get() = devicesByAddress.values.filter { it.status == BleConnectionStatus.CONNECTED }

    val connectedCount: Int get() = connectedDevices.size
    val isConnected: Boolean get() = connectedCount > 0

    val status: BleConnectionStatus
        get() = when {
            connectedCount > 0 -> BleConnectionStatus.CONNECTED
            devicesByAddress.values.any { it.status == BleConnectionStatus.DISCOVERING } ->
                BleConnectionStatus.DISCOVERING
            devicesByAddress.values.any { it.status == BleConnectionStatus.CONNECTING } ->
                BleConnectionStatus.CONNECTING
            else -> BleConnectionStatus.DISCONNECTED
        }

    val connectedAddress: String? get() = connectedDevices.firstOrNull()?.address
    val connectedName: String?
        get() = when (connectedCount) {
            0 -> null
            1 -> connectedDevices.first().name
            else -> "$connectedCount tiras LED"
        }
    val activeCharUuid: String? get() = connectedDevices.firstOrNull()?.activeCharUuid
    val detectedProfile: ProtocolProfile
        get() = connectedDevices.firstOrNull()?.detectedProfile ?: ProtocolProfile.LEDCAR_01
}

class SymphonyBleManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _state = MutableStateFlow(
        BleUiState(
            isBluetoothSupported = bluetoothManager != null && adapter != null,
            isBluetoothEnabled = adapter?.isEnabled == true,
        )
    )
    val state: StateFlow<BleUiState> = _state.asStateFlow()

    private data class LiveColorTarget(
        val primaryArgb: Int,
        val secondaryArgb: Int,
        val dualZoneSplit: Boolean,
        val brightnessPercent: Int,
        val defaultColorOrder: ColorOrder,
        val pureLedCalibration: Boolean,
        val stripBalancePercent: Int,
    )

    private class BleNode(
        val address: String,
        val name: String,
        var gatt: BluetoothGatt? = null,
        var writeChar: BluetoothGattCharacteristic? = null,
        var footwellChar: BluetoothGattCharacteristic? = null,
        var status: BleConnectionStatus = BleConnectionStatus.CONNECTING,
        var detectedProfile: ProtocolProfile = ProtocolProfile.LEDCAR_01,
        var activeCharUuid: String? = null,
        var lastTxHex: String? = null,
        var lastSentPackets: List<ByteArray>? = null,
        @Volatile var lastWriteElapsedMs: Long = 0L,
        @Volatile var lastStripKeepaliveMs: Long = 0L,
        @Volatile var lastFootwellKeepaliveMs: Long = 0L,
        @Volatile var pendingDelayedFootwellWakeElapsedMs: Long = 0L,
        @Volatile var consecutiveWriteFailures: Int = 0,
        @Volatile var consecutiveNoCb: Int = 0,
        @Volatile var hasSeenWriteCallback: Boolean = false,
        @Volatile var pendingWrite: CompletableDeferred<Boolean>? = null,
        var connectTimeoutJob: Job? = null,
    )

    private val nodes = ConcurrentHashMap<String, BleNode>()
    private val manuallyDisconnectedAddresses = ConcurrentHashMap.newKeySet<String>()
    private val connectRetriesByAddress = ConcurrentHashMap<String, AtomicInteger>()
    private val consecutiveTimeoutsByAddress = ConcurrentHashMap<String, AtomicInteger>()
    private val scanMissesByAddress = ConcurrentHashMap<String, AtomicInteger>()
    private val scannedDevicesCache = ConcurrentHashMap<String, BluetoothDevice>()
    private val scannedRssiCache = ConcurrentHashMap<String, Int>()
    private val pendingCloseReadyElapsedMs = ConcurrentHashMap<String, Long>()
    private val deviceProfileOverrides = ConcurrentHashMap<String, ProtocolProfile>()
    private val deviceColorOrderOverrides = ConcurrentHashMap<String, ColorOrder>()

    private val gattWriteMutex = Mutex()
    private val connectSequenceMutex = Mutex()
    private val controlChannel = Channel<Pair<String, ByteArray>>(capacity = 96)
    private val pendingLiveTarget = AtomicReference<LiveColorTarget?>(null)
    private val lastDispatchedTarget = AtomicReference<LiveColorTarget?>(null)
    private val liveSignalChannel = Channel<Unit>(capacity = Channel.CONFLATED)
    private val forceResendLive = AtomicBoolean(false)
    private val isReconnectScanning = AtomicBoolean(false)
    private var dispatchJob: Job? = null
    private var scanJob: Job? = null

    @Volatile
    private var lastPowerOn: Boolean = true

    @Volatile
    private var lastHwBrightness: Int = 100

    @Volatile
    private var lastGlobalStripTxElapsedMs: Long = 0L

    @Volatile
    private var lastGlobalFootwellTxElapsedMs: Long = 0L

    @Volatile
    private var lastUiTxEmitElapsedMs: Long = 0L

    @Volatile
    private var ultraStableLongStrips: Boolean = true

    @Volatile
    private var strip7bColorOrderOverride: ColorOrder? = null

    @Volatile
    private var footwell7eColorOrderOverride: ColorOrder? = null

    fun setUltraStableLongStrips(enabled: Boolean) {
        ultraStableLongStrips = enabled
    }

    fun setChannelColorOrderOverrides(strip7b: ColorOrder?, footwell7e: ColorOrder?) {
        strip7bColorOrderOverride = strip7b
        footwell7eColorOrderOverride = footwell7e
        nodes.values.forEach { it.lastSentPackets = null }
        forceResendLive.set(true)
        liveSignalChannel.trySend(Unit)
    }

    fun setKnownHwBrightness(brightnessPercent: Int) {
        lastHwBrightness = brightnessPercent.coerceIn(10, 100)
    }

    init {
        startDispatchLoop()
    }

    // Prioritize 0xFFE1 first for LEDCAR-01 / VGETTING / LED LAMP controllers
    private val preferredCharPrefixes = listOf(
        "0000ffe1",
        "0000fff3",
        "0000fff1",
        "0000ee01",
        "0000ae01",
        "0000ffd9",
        "0000ffe9",
    )

    private val ledKeywords = listOf(
        "LEDCAR", "LEDDMX", "CAR", "LED", "ELK", "BLEDOM", "MELK", "BJ_",
        "SYMPHONY", "LAMP", "TRIONES", "SP110", "QHM", "LOTUS", "RGB", "LIGHT",
    )

    private val discoveredMap = linkedMapOf<String, ScannedBleDevice>()

    fun hasBleScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasBleConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isManuallyDisconnected(address: String): Boolean =
        manuallyDisconnectedAddresses.contains(address)

    fun refreshAdapterState() {
        val bt = adapter
        _state.update {
            it.copy(
                isBluetoothSupported = bt != null,
                isBluetoothEnabled = bt?.isEnabled == true,
            )
        }
    }

    fun handleBluetoothAdapterStateChanged(isEnabled: Boolean) {
        DiagnosticLogger.log("BLE", "Adaptador BT -> isEnabled=$isEnabled")
        if (!isEnabled) {
            // Clear stale GATT nodes without marking manually disconnected so ACC-ON reconnects cleanly
            nodes.keys.toList().forEach { closeNodeInternal(it) }
            publishNodesState()
            _state.update {
                it.copy(
                    isScanning = false,
                    isBluetoothEnabled = false,
                    statusMessage = "Bluetooth apagado (esperando encendido del coche)",
                )
            }
        } else {
            _state.update {
                it.copy(
                    isBluetoothEnabled = true,
                    statusMessage = null,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun tryAutoEnableBluetooth(): Boolean {
        val bt = adapter ?: return false
        if (bt.isEnabled) {
            refreshAdapterState()
            return true
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val canTry = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                hasBleConnectPermission()
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADMIN) ==
                    PackageManager.PERMISSION_GRANTED
            }
            if (canTry) {
                val requested = runCatching { bt.enable() }.getOrDefault(false)
                if (requested) {
                    _state.update {
                        it.copy(statusMessage = "Activando Bluetooth automáticamente…")
                    }
                    return true
                }
            }
        }
        return false
    }

    fun setSelectedProfile(profile: ProtocolProfile) {
        _state.update { it.copy(selectedProfile = profile) }
    }

    fun setDeviceOverrides(
        profiles: Map<String, ProtocolProfile>,
        colorOrders: Map<String, ColorOrder>,
    ) {
        deviceProfileOverrides.clear()
        deviceProfileOverrides.putAll(profiles)
        deviceColorOrderOverrides.clear()
        deviceColorOrderOverrides.putAll(colorOrders)
        nodes.values.forEach { it.lastSentPackets = null }
        forceResendLive.set(true)
        liveSignalChannel.trySend(Unit)
    }

    fun effectiveProfileForAddress(address: String, detected: ProtocolProfile): ProtocolProfile {
        val perDevice = deviceProfileOverrides[address]
        if (perDevice != null && perDevice != ProtocolProfile.AUTO) return perDevice
        val globalSelected = _state.value.selectedProfile
        return if (globalSelected == ProtocolProfile.AUTO) detected else globalSelected
    }

    private fun effectiveProfileFor(node: BleNode): ProtocolProfile =
        effectiveProfileForAddress(node.address, node.detectedProfile)

    private fun effectiveColorOrderFor(node: BleNode, defaultOrder: ColorOrder): ColorOrder =
        deviceColorOrderOverrides[node.address] ?: defaultOrder

    private fun effectiveStrip7bOrderFor(node: BleNode, defaultOrder: ColorOrder): ColorOrder =
        strip7bColorOrderOverride ?: effectiveColorOrderFor(node, defaultOrder)

    private fun effectiveFootwell7eOrderFor(node: BleNode, defaultOrder: ColorOrder): ColorOrder =
        footwell7eColorOrderOverride ?: effectiveColorOrderFor(node, defaultOrder)

    fun effectiveProfile(): ProtocolProfile {
        val selected = _state.value.selectedProfile
        return if (selected == ProtocolProfile.AUTO) _state.value.detectedProfile else selected
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val addrKey = device.address.uppercase()
            scannedDevicesCache[addrKey] = device
            scannedRssiCache[addrKey] = result.rssi
            val name = result.scanRecord?.deviceName ?: device.name ?: "Dispositivo BLE"
            val upper = name.uppercase()
            val isLikelyLed = ledKeywords.any { upper.contains(it) }
            val entry = ScannedBleDevice(
                address = device.address,
                name = name,
                rssi = result.rssi,
                isLikelyLedController = isLikelyLed,
            )
            synchronized(discoveredMap) {
                discoveredMap[device.address] = entry
                val sorted = discoveredMap.values.sortedWith(
                    compareByDescending<ScannedBleDevice> { it.isLikelyLedController }
                        .thenByDescending { it.rssi }
                )
                _state.update { it.copy(discoveredDevices = sorted) }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _state.update {
                it.copy(
                    isScanning = false,
                    statusMessage = "Error al escanear BLE (código $errorCode)",
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(durationMs: Long = 10_000L) {
        refreshAdapterState()
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _state.update { it.copy(statusMessage = "Activa el Bluetooth en la radio primero") }
            return
        }
        if (!hasBleScanPermission()) {
            _state.update { it.copy(statusMessage = "Faltan permisos de Bluetooth") }
            return
        }
        val scanner = bt.bluetoothLeScanner ?: run {
            _state.update { it.copy(statusMessage = "Escáner BLE no disponible") }
            return
        }

        stopScan()
        synchronized(discoveredMap) { discoveredMap.clear() }
        _state.update {
            it.copy(
                isScanning = true,
                discoveredDevices = emptyList(),
                statusMessage = null,
            )
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            scanner.startScan(null, settings, scanCallback)
        }.onFailure { err ->
            _state.update {
                it.copy(isScanning = false, statusMessage = err.localizedMessage)
            }
            return
        }

        scanJob = scope.launch {
            delay(durationMs)
            stopScan()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (_state.value.isScanning && hasBleScanPermission()) {
            runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
        _state.update { it.copy(isScanning = false) }
    }

    @SuppressLint("MissingPermission")
    fun connect(
        address: String,
        displayName: String? = null,
        resetRetries: Boolean = true,
        preferAutoConnect: Boolean = false,
    ) {
        refreshAdapterState()
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _state.update { it.copy(statusMessage = "Bluetooth desactivado") }
            return
        }
        if (!hasBleConnectPermission()) {
            _state.update { it.copy(statusMessage = "Permiso BLUETOOTH_CONNECT requerido") }
            return
        }

        val existing = nodes[address]
        if (existing != null &&
            (existing.status == BleConnectionStatus.CONNECTED ||
                existing.status == BleConnectionStatus.CONNECTING ||
                existing.status == BleConnectionStatus.DISCOVERING)
        ) {
            return
        }

        // Stop any active scan before connectGatt: TS10 Realtek/Unisoc BLE chips fail GATT 133
        // when scanning and initiating a new connection concurrently.
        stopScan()

        if (resetRetries) {
            connectRetriesByAddress[address] = AtomicInteger(0)
            consecutiveTimeoutsByAddress.remove(address)
            scanMissesByAddress.remove(address)
        }
        manuallyDisconnectedAddresses.remove(address)
        closeNodeInternal(address, immediateClose = true)

        val addrKey = address.uppercase()
        val cachedDevice = scannedDevicesCache[addrKey]
        val device: BluetoothDevice = cachedDevice ?: try {
            bt.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            _state.update { it.copy(statusMessage = "Dirección MAC inválida") }
            return
        }

        val rssiNote = scannedRssiCache[addrKey]?.let { " rssi=${it}dBm" }.orEmpty()
        val modeLabel = if (preferAutoConnect) "AUTO" else "DIRECT"
        val name = displayName ?: runCatching { device.name }.getOrNull() ?: "LEDCAR"
        val node = BleNode(
            address = address,
            name = name,
            status = BleConnectionStatus.CONNECTING,
            detectedProfile = LedProtocol.detectProfile(name, null),
        )
        nodes[address] = node
        DiagnosticLogger.log("BLE", "Conectando GATT($modeLabel) a $name($address)$rssiNote…")
        publishNodesState()

        val callback = createGattCallback(address)
        node.gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, preferAutoConnect, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, preferAutoConnect, callback)
        }
        val timeoutMs = if (preferAutoConnect) 15_000L else 9_500L
        node.connectTimeoutJob = scope.launch {
            delay(timeoutMs)
            val current = nodes[address]
            if (current === node && current.status != BleConnectionStatus.CONNECTED) {
                val connState = runCatching {
                    bluetoothManager?.getConnectionState(device, BluetoothProfile.GATT)
                }.getOrNull() ?: -1
                val timeouts = consecutiveTimeoutsByAddress
                    .computeIfAbsent(address) { AtomicInteger(0) }
                    .incrementAndGet()
                DiagnosticLogger.log(
                    "BLE",
                    "Timeout conexión($modeLabel #$timeouts) $name($address) ${timeoutMs / 1000}s connState=$connState",
                    isError = true,
                )
                closeNodeInternal(address, clearGattCache = true, immediateClose = false)
                publishNodesState("$name sin respuesta ($modeLabel)")
                // Avoid endless tight timeout storms: let scan-first reconnectJob handle retries after 2 misses
                if (timeouts <= 1) {
                    scheduleImmediateRetryIfEligible(address, name, allowAutoConnectFallback = false)
                }
            }
        }
    }

    fun disconnect(address: String) {
        manuallyDisconnectedAddresses.add(address)
        connectRetriesByAddress.remove(address)
        consecutiveTimeoutsByAddress.remove(address)
        scanMissesByAddress.remove(address)
        closeNodeInternal(address, immediateClose = true)
        publishNodesState()
    }

    fun disconnectAll() {
        nodes.keys.toList().forEach { addr ->
            manuallyDisconnectedAddresses.add(addr)
            connectRetriesByAddress.remove(addr)
            consecutiveTimeoutsByAddress.remove(addr)
            scanMissesByAddress.remove(addr)
            closeNodeInternal(addr, immediateClose = true)
        }
        publishNodesState()
    }

    fun setStatusMessage(message: String?) {
        _state.update { it.copy(statusMessage = message) }
    }

    fun clearControlQueue() {
        while (controlChannel.tryReceive().isSuccess) {
            // drained
        }
    }

    fun resetAndForgetAll() {
        stopScan()
        clearControlQueue()
        pendingLiveTarget.set(null)
        lastDispatchedTarget.set(null)
        forceResendLive.set(false)
        deviceProfileOverrides.clear()
        deviceColorOrderOverrides.clear()
        manuallyDisconnectedAddresses.clear()
        connectRetriesByAddress.clear()
        consecutiveTimeoutsByAddress.clear()
        scanMissesByAddress.clear()
        scannedDevicesCache.clear()
        scannedRssiCache.clear()
        pendingCloseReadyElapsedMs.clear()
        synchronized(discoveredMap) { discoveredMap.clear() }
        nodes.keys.toList().forEach { addr ->
            closeNodeInternal(addr, clearGattCache = true, immediateClose = true)
        }
        lastPowerOn = true
        lastHwBrightness = 100
        lastGlobalStripTxElapsedMs = 0L
        lastGlobalFootwellTxElapsedMs = 0L
        ultraStableLongStrips = true
        strip7bColorOrderOverride = null
        footwell7eColorOrderOverride = null
        DiagnosticLogger.log("RESET", "GATT cache, colas y controladores olvidados")
        _state.update {
            it.copy(
                selectedProfile = ProtocolProfile.AUTO,
                devicesByAddress = emptyMap(),
                discoveredDevices = emptyList(),
                lastTxHex = "--",
                lastWriteLatencyMs = 0L,
                statusMessage = "Reseteo completo listo. Toca ambos LEDCAR-01 para vincularlos de nuevo.",
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeNodeInternal(
        address: String,
        clearGattCache: Boolean = false,
        immediateClose: Boolean = false,
    ) {
        val node = nodes.remove(address) ?: return
        node.connectTimeoutJob?.cancel()
        node.connectTimeoutJob = null
        node.pendingWrite?.complete(false)
        node.pendingWrite = null
        node.writeChar = null
        node.footwellChar = null
        node.lastSentPackets = null
        val oldGatt = node.gatt
        node.gatt = null
        if (oldGatt != null && hasBleConnectPermission()) {
            if (immediateClose) {
                runCatching {
                    oldGatt.disconnect()
                    if (clearGattCache) {
                        refreshGattCache(oldGatt)
                    }
                    oldGatt.close()
                }
            } else {
                // On Android 10 Unisoc (TS10), calling close() 0.1ms after disconnect() can wedge clientIf.
                // Give the stack ~220ms to release the link before refresh()+close().
                val readyAt = SystemClock.elapsedRealtime() + 280L
                pendingCloseReadyElapsedMs[address] = readyAt
                runCatching { oldGatt.disconnect() }
                scope.launch {
                    delay(140L)
                    if (clearGattCache) {
                        runCatching { refreshGattCache(oldGatt) }
                    }
                    delay(80L)
                    runCatching { oldGatt.close() }
                }
            }
        }
    }

    private fun refreshGattCache(gatt: BluetoothGatt) {
        runCatching {
            val refreshMethod = gatt.javaClass.getMethod("refresh")
            refreshMethod.invoke(gatt)
        }
    }

    private fun isAnyHandshakeInProgress(): Boolean =
        isReconnectScanning.get() || nodes.values.any {
            it.status == BleConnectionStatus.CONNECTING ||
                it.status == BleConnectionStatus.DISCOVERING
        }

    private suspend fun awaitPendingCloseIfNeeded(address: String) {
        val readyAt = pendingCloseReadyElapsedMs[address] ?: return
        val waitMs = (readyAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        if (waitMs > 0L) {
            delay(waitMs)
        }
    }

    private fun scheduleImmediateRetryIfEligible(
        address: String,
        name: String,
        allowAutoConnectFallback: Boolean = false,
    ) {
        if (manuallyDisconnectedAddresses.contains(address)) return
        if (adapter?.isEnabled != true || !hasBleConnectPermission()) return
        val counter = connectRetriesByAddress.computeIfAbsent(address) { AtomicInteger(0) }
        val attempt = counter.incrementAndGet()
        if (attempt > 2) return
        val backoffMs = if (attempt == 1) 1400L else 2800L
        DiagnosticLogger.log("BLE", "Reintento rápido #$attempt para $name($address)…")
        scope.launch {
            delay(backoffMs)
            awaitPendingCloseIfNeeded(address)
            // Wait up to 3.0s if a sibling controller is mid-handshake to prevent TS10 GATT 133 collisions
            var waited = 0L
            while (waited < 3000L && nodes.any { (addr, n) ->
                    addr != address && (n.status == BleConnectionStatus.CONNECTING || n.status == BleConnectionStatus.DISCOVERING)
                }
            ) {
                delay(180L)
                waited += 180L
            }
            if (!manuallyDisconnectedAddresses.contains(address) && nodes[address] == null) {
                val useAuto = allowAutoConnectFallback && (consecutiveTimeoutsByAddress[address]?.get() ?: 0) >= 2
                connect(address, name, resetRetries = false, preferAutoConnect = useAuto)
            }
        }
    }

    /**
     * Targeted low-latency scan for TS10 car head units:
     * caches fresh ScanResult.device handles & RSSI, stops early once all pending addresses appear,
     * and pauses sibling keepalives while scanning so the single BLE radio is uncontested.
     */
    @SuppressLint("MissingPermission")
    suspend fun warmupScanBeforeReconnect(
        durationMs: Long = 1800L,
        targetAddresses: Set<String> = emptySet(),
    ): Set<String> {
        val bt = adapter ?: return emptySet()
        if (!bt.isEnabled || !hasBleScanPermission() || _state.value.isScanning) return emptySet()
        if (nodes.values.any {
                it.status == BleConnectionStatus.CONNECTING ||
                    it.status == BleConnectionStatus.DISCOVERING
            }
        ) {
            return emptySet()
        }
        val scanner = bt.bluetoothLeScanner ?: return emptySet()
        val normalizedTargets = targetAddresses.map { it.uppercase() }.toSet()
        val found = ConcurrentHashMap.newKeySet<String>()
        val targetCallback = object : ScanCallback() {
            @SuppressLint("MissingPermission")
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val addrKey = device.address.uppercase()
                scannedDevicesCache[addrKey] = device
                scannedRssiCache[addrKey] = result.rssi
                if (normalizedTargets.isEmpty() || addrKey in normalizedTargets) {
                    found.add(addrKey)
                }
                val name = result.scanRecord?.deviceName ?: device.name ?: "Dispositivo BLE"
                val entry = ScannedBleDevice(
                    address = device.address,
                    name = name,
                    rssi = result.rssi,
                    isLikelyLedController = ledKeywords.any { name.uppercase().contains(it) },
                )
                synchronized(discoveredMap) {
                    discoveredMap[device.address] = entry
                }
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        isReconnectScanning.set(true)
        try {
            val started = runCatching {
                scanner.startScan(null, settings, targetCallback)
                true
            }.getOrDefault(false)
            if (!started) return emptySet()

            val deadline = SystemClock.elapsedRealtime() + durationMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (normalizedTargets.isNotEmpty() && found.containsAll(normalizedTargets)) {
                    break
                }
                delay(120L)
            }
            runCatching { scanner.stopScan(targetCallback) }
        } finally {
            isReconnectScanning.set(false)
        }
        return found.toSet()
    }

    /**
     * Serializes controller connections via connectSequenceMutex so dual LEDCAR-01 nodes
     * finish GATT service discovery one-by-one without radio collisions or GATT 133 failures.
     * When fromAutoReconnect = true, uses scan-first gating so an offline/wedged controller
     * never triggers an endless blind 10s connectGatt timeout storm.
     */
    suspend fun connectSavedBatchSequential(
        devices: List<Pair<String, String>>,
        warmupMs: Long = 1800L,
        fromAutoReconnect: Boolean = false,
    ) {
        if (devices.isEmpty()) return
        connectSequenceMutex.withLock {
            val pending = devices.filter { (addr, _) ->
                !manuallyDisconnectedAddresses.contains(addr) && nodes[addr] == null
            }
            if (pending.isEmpty()) return@withLock

            val scanDuration = if (fromAutoReconnect) maxOf(warmupMs, 2400L) else warmupMs
            val targetSet = pending.map { it.first.uppercase() }.toSet()
            val foundSet = warmupScanBeforeReconnect(scanDuration, targetSet)
            delay(200L)

            for ((address, displayName) in pending) {
                if (manuallyDisconnectedAddresses.contains(address)) continue
                val existing = nodes[address]
                if (existing != null && existing.status == BleConnectionStatus.CONNECTED) continue

                val addrKey = address.uppercase()
                val seenInScan = addrKey in foundSet
                if (seenInScan) {
                    scanMissesByAddress.remove(address)
                    val rssi = scannedRssiCache[addrKey]
                    DiagnosticLogger.log("BLE", "Scan vio $displayName($address) rssi=${rssi ?: "?"}dBm")
                } else if (fromAutoReconnect) {
                    val misses = scanMissesByAddress
                        .computeIfAbsent(address) { AtomicInteger(0) }
                        .incrementAndGet()
                    // Only attempt 1 blind direct connect every 3rd scan miss in case the chip hides adv packets
                    val shouldBlindProbe = (misses % 3 == 0)
                    DiagnosticLogger.log(
                        "BLE",
                        if (shouldBlindProbe) {
                            "$displayName($address) no visto en scan (#$misses) -> prueba directa"
                        } else {
                            "$displayName($address) no visto en scan (#$misses) -> esperando señal"
                        },
                    )
                    if (!shouldBlindProbe) {
                        _state.update {
                            it.copy(statusMessage = "Buscando $displayName (sin señal BLE aún)…")
                        }
                        continue
                    }
                }

                awaitPendingCloseIfNeeded(address)
                val timeoutsSoFar = consecutiveTimeoutsByAddress[address]?.get() ?: 0
                val useAutoConnect = fromAutoReconnect && seenInScan && timeoutsSoFar >= 2 && (timeoutsSoFar % 2 == 0)

                connect(
                    address = address,
                    displayName = displayName,
                    resetRetries = !fromAutoReconnect,
                    preferAutoConnect = useAutoConnect,
                )
                val maxWait = if (useAutoConnect) 15_500L else 10_000L
                val deadline = SystemClock.elapsedRealtime() + maxWait
                while (SystemClock.elapsedRealtime() < deadline) {
                    val st = nodes[address]?.status
                    if (st == null || st == BleConnectionStatus.CONNECTED) break
                    delay(140L)
                }
                // Let controller #1's full CTRL restore finish on 12V before starting #2 GATT handshake
                delay(1250L)
            }
        }
    }

    suspend fun connectSequential(address: String, displayName: String? = null, maxWaitMs: Long = 9000L) {
        connectSequenceMutex.withLock {
            connect(address, displayName, resetRetries = true)
            val deadline = SystemClock.elapsedRealtime() + maxWaitMs
            while (SystemClock.elapsedRealtime() < deadline) {
                val st = nodes[address]?.status
                if (st == null || st == BleConnectionStatus.CONNECTED) break
                delay(140L)
            }
            delay(400L)
        }
    }

    private fun publishNodesState(errorMsg: String? = null) {
        val snapshot = nodes.values.associate { n ->
            n.address to ConnectedDeviceInfo(
                address = n.address,
                name = n.name,
                status = n.status,
                activeCharUuid = n.activeCharUuid,
                detectedProfile = n.detectedProfile,
                lastTxHex = n.lastTxHex,
            )
        }
        _state.update {
            it.copy(
                devicesByAddress = snapshot,
                statusMessage = errorMsg ?: it.statusMessage,
            )
        }
    }

    private fun createGattCallback(address: String) = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val node = nodes[address] ?: return
            if (node.gatt !== g) return

            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                DiagnosticLogger.log("GATT", "${node.name}($address) CONNECTED -> descubriendo servicios")
                node.status = BleConnectionStatus.DISCOVERING
                publishNodesState()
                scope.launch {
                    // Brief link-layer settle before discoverServices improves reliability on TS10 chips;
                    // keep balanced connection priority so dual controllers & car BT audio never starve.
                    delay(180L)
                    if (nodes[address]?.gatt === g && hasBleConnectPermission()) {
                        runCatching { g.discoverServices() }
                    }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val nodeName = node.name
                val isErr = status != BluetoothGatt.GATT_SUCCESS && status != 0
                DiagnosticLogger.log(
                    "GATT",
                    "$nodeName($address) DISCONNECTED status=$status",
                    isError = isErr,
                )
                closeNodeInternal(address, clearGattCache = isErr)
                publishNodesState(
                    if (isErr) {
                        "$nodeName desconectado (código $status)"
                    } else null
                )
                if (isErr) {
                    scheduleImmediateRetryIfEligible(address, nodeName)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val node = nodes[address] ?: return
            if (node.gatt !== g) return

            if (status != BluetoothGatt.GATT_SUCCESS) {
                val nodeName = node.name
                DiagnosticLogger.log("GATT", "$nodeName($address) onServicesDiscovered ERR status=$status", isError = true)
                closeNodeInternal(address, clearGattCache = true)
                publishNodesState("Error GATT en $nodeName ($status)")
                scheduleImmediateRetryIfEligible(address, nodeName)
                return
            }

            val allChars = g.services.flatMap { it.characteristics }
            val writable = allChars.filter { c ->
                (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 ||
                    (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
            }

            val chosen = preferredCharPrefixes.firstNotNullOfOrNull { prefix ->
                writable.firstOrNull { it.uuid.toString().lowercase().startsWith(prefix) }
            } ?: writable.firstOrNull()

            if (chosen == null) {
                DiagnosticLogger.log("GATT", "${node.name}($address) sin característica escribible", isError = true)
                closeNodeInternal(address)
                publishNodesState("${node.name} no tiene característica LED escribible")
                return
            }

            val uuidStr = chosen.uuid.toString()
            val secondaryFootwell = writable.firstOrNull { c ->
                c !== chosen && (
                    c.uuid.toString().lowercase().startsWith("0000fff3") ||
                        c.uuid.toString().lowercase().startsWith("0000fff1")
                    )
            }
            val allWritableStr = writable.joinToString(",") {
                it.uuid.toString().take(8).uppercase()
            }
            val props = chosen.properties
            val writeMode = if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) "NO_RSP" else "DEFAULT"
            node.connectTimeoutJob?.cancel()
            node.connectTimeoutJob = null
            connectRetriesByAddress.remove(address)
            consecutiveTimeoutsByAddress.remove(address)
            scanMissesByAddress.remove(address)
            node.writeChar = chosen
            node.footwellChar = secondaryFootwell
            node.activeCharUuid = uuidStr
            node.detectedProfile = LedProtocol.detectProfile(node.name, uuidStr)
            node.lastStripKeepaliveMs = 0L
            node.lastFootwellKeepaliveMs = 0L
            node.pendingDelayedFootwellWakeElapsedMs = 0L
            node.status = BleConnectionStatus.CONNECTED
            DiagnosticLogger.log(
                "GATT",
                "${node.name}($address) LISTO uuid=${uuidStr.take(8)} chars=[$allWritableStr] mode=$writeMode profile=${node.detectedProfile.id}",
            )
            _state.update { it.copy(statusMessage = null) }
            publishNodesState()
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            val node = nodes[address] ?: return
            if (node.gatt !== g) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                DiagnosticLogger.log("GATT", "${node.name}($address) write cb FAIL status=$status", isError = true)
            }
            node.pendingWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    /**
     * Global serialized lockstep BLE dispatcher:
     * 1) Sends control commands (power/brightness) first and invalidates cached live packets.
     * 2) Computes packets from the latest atomic LiveColorTarget at send time so conflation can
     *    NEVER drop a 0x7E or 0x7B diff!
     * 3) Fires Phase 1 (0x7B strips) across controllers in ~18ms, waits safe ~82ms per-MCU for
     *    long WS281x strip latching, then fires Phase 2 (0x7E footwells) across controllers in ~18ms.
     */
    private fun startDispatchLoop() {
        dispatchJob?.cancel()
        dispatchJob = scope.launch {
            while (isActive) {
                val stable = ultraStableLongStrips
                val ctrlGapMs = if (stable) 165L else 95L
                val interControllerGapMs = if (stable) 45L else 24L
                val sameNodePhaseMinMs = if (stable) 200L else 115L
                val postBatchCooldownMs = if (stable) 190L else 100L

                val ctrl = controlChannel.tryReceive().getOrNull()
                if (ctrl != null) {
                    val (addr, bytes) = ctrl
                    val node = nodes[addr]
                    if (node != null && node.status == BleConnectionStatus.CONNECTED) {
                        node.lastSentPackets = null
                        val ok = writeBytesSerialized(node, bytes, note = "CTRL")
                        if (ok && bytes.isNotEmpty()) {
                            val nowCtrl = SystemClock.elapsedRealtime()
                            when (bytes[0]) {
                                0x7B.toByte() -> lastGlobalStripTxElapsedMs = nowCtrl
                                0x7E.toByte() -> lastGlobalFootwellTxElapsedMs = nowCtrl
                            }
                        }
                        delay(ctrlGapMs)
                    }
                    continue
                }

                // Drain wake signals and read the latest desired LiveColorTarget atomically
                while (liveSignalChannel.tryReceive().isSuccess) {
                    // drained
                }
                val target = pendingLiveTarget.getAndSet(null)
                val forceAll = forceResendLive.getAndSet(false)
                if (target != null) {
                    lastDispatchedTarget.set(target)
                    val connectedNodes = nodes.values
                        .filter { it.status == BleConnectionStatus.CONNECTED }
                        .sortedBy { it.address }

                    if (connectedNodes.isNotEmpty()) {
                        val planned = ArrayList<Pair<BleNode, List<ByteArray>>>(connectedNodes.size)
                        val diffed = ArrayList<Pair<BleNode, List<ByteArray?>>>(connectedNodes.size)

                        connectedNodes.forEachIndexed { idx, node ->
                            val stripArgb = if (target.dualZoneSplit && connectedNodes.size > 1 && idx % 2 == 1) {
                                target.secondaryArgb
                            } else {
                                target.primaryArgb
                            }
                            val footwellArgb = if (target.dualZoneSplit) target.secondaryArgb else stripArgb
                            val packets = LedProtocol.buildColorPackets(
                                profile = effectiveProfileFor(node),
                                stripArgb = stripArgb,
                                footwellArgb = footwellArgb,
                                brightnessPercent = target.brightnessPercent,
                                colorOrder = effectiveColorOrderFor(node, target.defaultColorOrder),
                                pureLedCalibration = target.pureLedCalibration,
                                stripBalancePercent = target.stripBalancePercent,
                                strip7bColorOrder = effectiveStrip7bOrderFor(node, target.defaultColorOrder),
                                footwell7eColorOrder = effectiveFootwell7eOrderFor(node, target.defaultColorOrder),
                            )
                            val prev = if (forceAll) null else node.lastSentPackets
                            val toSend = packets.mapIndexed { i, pkt ->
                                val prevPkt = prev?.getOrNull(i)
                                if (prevPkt != null && prevPkt.contentEquals(pkt)) null else pkt
                            }
                            if (toSend.any { it != null }) {
                                planned.add(node to packets)
                                diffed.add(node to toSend)
                            }
                        }

                        if (diffed.isNotEmpty()) {
                            // Phase 1: push primary (0x7B) across all controllers nearly simultaneously
                            var sentPrimaryCount = 0
                            for ((i, entry) in diffed.withIndex()) {
                                if (!isActive) break
                                val (node, toSend) = entry
                                val pkt0 = toSend.getOrNull(0) ?: continue
                                if (node.status != BleConnectionStatus.CONNECTED) continue
                                if (sentPrimaryCount > 0) delay(interControllerGapMs)
                                val ok = writeBytesSerialized(node, pkt0, note = "LIVE-P1")
                                if (ok) {
                                    val doneElapsed = SystemClock.elapsedRealtime()
                                    markPacketSent(node, 0, planned[i].second[0], planned[i].second.size)
                                    if (pkt0.isNotEmpty()) {
                                        when (pkt0[0]) {
                                            0x7B.toByte() -> {
                                                node.lastStripKeepaliveMs = doneElapsed
                                                lastGlobalStripTxElapsedMs = doneElapsed
                                            }
                                            0x7E.toByte() -> {
                                                node.lastFootwellKeepaliveMs = doneElapsed
                                                lastGlobalFootwellTxElapsedMs = doneElapsed
                                            }
                                        }
                                    }
                                }
                                sentPrimaryCount++
                            }

                            // Phase 2: wait per-node WS281x strip latch AND global 0x7E RF air-gap between controllers
                            val hasFootwells = diffed.any { it.second.size > 1 && it.second[1] != null }
                            if (hasFootwells) {
                                val footwellRfGapMs = if (stable) 140L else 90L
                                for ((i, entry) in diffed.withIndex()) {
                                    if (!isActive) break
                                    val (node, toSend) = entry
                                    val pkt1 = toSend.getOrNull(1) ?: continue
                                    if (node.status != BleConnectionStatus.CONNECTED) continue
                                    val nowElapsed = SystemClock.elapsedRealtime()
                                    val waitSameNode = (sameNodePhaseMinMs - (nowElapsed - node.lastWriteElapsedMs)).coerceAtLeast(0L)
                                    val waitGlobalRf = (footwellRfGapMs - (nowElapsed - lastGlobalFootwellTxElapsedMs)).coerceAtLeast(0L)
                                    val needWait = maxOf(waitSameNode, waitGlobalRf)
                                    if (needWait > 0L) {
                                        delay(needWait)
                                    }
                                    val ok = writeBytesSerialized(node, pkt1, note = "LIVE-P2")
                                    if (ok) {
                                        val doneElapsed = SystemClock.elapsedRealtime()
                                        markPacketSent(node, 1, planned[i].second[1], planned[i].second.size)
                                        node.lastFootwellKeepaliveMs = doneElapsed
                                        lastGlobalFootwellTxElapsedMs = doneElapsed
                                    }
                                }
                            }

                            delay(postBatchCooldownMs)
                            continue
                        }
                    }
                } else if (lastPowerOn && !isAnyHandshakeInProgress()) {
                    val lastTarget = lastDispatchedTarget.get()
                    if (lastTarget != null) {
                        val now = SystemClock.elapsedRealtime()

                        // 1) One-shot delayed 12V footwell wake (+3.2s/+4.1s after connect ONLY, never loops):
                        // wakes slow-booting wireless 0x7E door/footwell RF receivers in quiet air.
                        val delayedBootNode = if (
                            (now - lastGlobalStripTxElapsedMs) >= 650L &&
                            (now - lastGlobalFootwellTxElapsedMs) >= 700L
                        ) {
                            nodes.values
                                .filter {
                                    it.status == BleConnectionStatus.CONNECTED &&
                                        it.pendingDelayedFootwellWakeElapsedMs in 1L..now
                                }
                                .minByOrNull { it.pendingDelayedFootwellWakeElapsedMs }
                        } else null

                        if (delayedBootNode != null) {
                            delayedBootNode.pendingDelayedFootwellWakeElapsedMs = 0L
                            val prof = effectiveProfileFor(delayedBootNode)
                            if (prof == ProtocolProfile.LEDCAR_01 || prof == ProtocolProfile.ELK_LED_LAMP) {
                                val wakePkt = LedProtocol.buildPowerPackets(ProtocolProfile.ELK_LED_LAMP, true).firstOrNull()
                                val brPkt = LedProtocol.buildBrightnessPacket(ProtocolProfile.ELK_LED_LAMP, lastHwBrightness)
                                val colorPkt = LedProtocol.buildColorPackets(
                                    profile = prof,
                                    stripArgb = lastTarget.primaryArgb,
                                    footwellArgb = lastTarget.secondaryArgb,
                                    brightnessPercent = lastTarget.brightnessPercent,
                                    colorOrder = effectiveColorOrderFor(delayedBootNode, lastTarget.defaultColorOrder),
                                    pureLedCalibration = lastTarget.pureLedCalibration,
                                    stripBalancePercent = lastTarget.stripBalancePercent,
                                    strip7bColorOrder = effectiveStrip7bOrderFor(delayedBootNode, lastTarget.defaultColorOrder),
                                    footwell7eColorOrder = effectiveFootwell7eOrderFor(delayedBootNode, lastTarget.defaultColorOrder),
                                ).lastOrNull()
                                if (wakePkt != null) {
                                    writeBytesSerialized(delayedBootNode, wakePkt, note = "BOOT-7E-ON")
                                    delay(ctrlGapMs)
                                }
                                if (brPkt != null && delayedBootNode.status == BleConnectionStatus.CONNECTED) {
                                    writeBytesSerialized(delayedBootNode, brPkt, note = "BOOT-7E-BR")
                                    delay(ctrlGapMs)
                                }
                                if (colorPkt != null && colorPkt.isNotEmpty() && colorPkt[0] == 0x7E.toByte() &&
                                    delayedBootNode.status == BleConnectionStatus.CONNECTED
                                ) {
                                    writeBytesSerialized(delayedBootNode, colorPkt, note = "BOOT-7E-RGB")
                                }
                                val doneElapsed = SystemClock.elapsedRealtime()
                                delayedBootNode.lastFootwellKeepaliveMs = doneElapsed
                                lastGlobalFootwellTxElapsedMs = doneElapsed
                                delay(60L)
                                continue
                            }
                        }

                        // 2) Quiet-air 0x7B long-strip self-heal keepalive (4.6s per controller, strictly
                        // isolated >= 700ms from any 0x7E RF burst so tail LEDs never stay glitched in Fijo mode).
                        if (
                            (now - lastGlobalFootwellTxElapsedMs) >= 900L &&
                            (now - lastGlobalStripTxElapsedMs) >= 1800L
                        ) {
                            val staleStripNode = nodes.values
                                .filter {
                                    it.status == BleConnectionStatus.CONNECTED &&
                                        it.lastStripKeepaliveMs > 0L &&
                                        (now - it.lastStripKeepaliveMs) >= 4600L
                                }
                                .sortedBy { it.lastStripKeepaliveMs }
                                .firstOrNull { node ->
                                    val prof = effectiveProfileFor(node)
                                    prof == ProtocolProfile.LEDCAR_01 ||
                                        prof == ProtocolProfile.LEDCAR_01_ONLY_7B ||
                                        prof == ProtocolProfile.LEDCAR_01_ALT
                                }
                            if (staleStripNode != null) {
                                val prof = effectiveProfileFor(staleStripNode)
                                val stripPkt = LedProtocol.buildColorPackets(
                                    profile = prof,
                                    stripArgb = lastTarget.primaryArgb,
                                    footwellArgb = lastTarget.secondaryArgb,
                                    brightnessPercent = lastTarget.brightnessPercent,
                                    colorOrder = effectiveColorOrderFor(staleStripNode, lastTarget.defaultColorOrder),
                                    pureLedCalibration = lastTarget.pureLedCalibration,
                                    stripBalancePercent = lastTarget.stripBalancePercent,
                                    strip7bColorOrder = effectiveStrip7bOrderFor(staleStripNode, lastTarget.defaultColorOrder),
                                    footwell7eColorOrder = effectiveFootwell7eOrderFor(staleStripNode, lastTarget.defaultColorOrder),
                                ).firstOrNull()
                                if (stripPkt != null && stripPkt.isNotEmpty() && stripPkt[0] == 0x7B.toByte()) {
                                    writeBytesSerialized(staleStripNode, stripPkt, note = "KEEPALIVE-7B")
                                    val doneElapsed = SystemClock.elapsedRealtime()
                                    staleStripNode.lastStripKeepaliveMs = doneElapsed
                                    lastGlobalStripTxElapsedMs = doneElapsed
                                }
                                delay(45L)
                                continue
                            }
                        }

                        // 3) Staggered 0x7E color-only keepalive (900ms global RF gap, >= 650ms after 0x7B)
                        val globalStaggerMs = 900L
                        val perNodePeriodMs = 2600L
                        if (
                            (now - lastGlobalFootwellTxElapsedMs) >= globalStaggerMs &&
                            (now - lastGlobalStripTxElapsedMs) >= 650L
                        ) {
                            val staleNode = nodes.values
                                .filter {
                                    it.status == BleConnectionStatus.CONNECTED &&
                                        it.lastFootwellKeepaliveMs > 0L &&
                                        (now - it.lastFootwellKeepaliveMs) >= perNodePeriodMs
                                }
                                .sortedBy { it.lastFootwellKeepaliveMs }
                                .firstOrNull { node ->
                                    val prof = effectiveProfileFor(node)
                                    prof == ProtocolProfile.LEDCAR_01 || prof == ProtocolProfile.ELK_LED_LAMP
                                }
                            if (staleNode != null) {
                                val elapsedSinceWrite = now - staleNode.lastWriteElapsedMs
                                if (elapsedSinceWrite < sameNodePhaseMinMs) {
                                    delay(sameNodePhaseMinMs - elapsedSinceWrite)
                                }
                                val prof = effectiveProfileFor(staleNode)
                                val packets = LedProtocol.buildColorPackets(
                                    profile = prof,
                                    stripArgb = lastTarget.primaryArgb,
                                    footwellArgb = lastTarget.secondaryArgb,
                                    brightnessPercent = lastTarget.brightnessPercent,
                                    colorOrder = effectiveColorOrderFor(staleNode, lastTarget.defaultColorOrder),
                                    pureLedCalibration = lastTarget.pureLedCalibration,
                                    stripBalancePercent = lastTarget.stripBalancePercent,
                                    strip7bColorOrder = effectiveStrip7bOrderFor(staleNode, lastTarget.defaultColorOrder),
                                    footwell7eColorOrder = effectiveFootwell7eOrderFor(staleNode, lastTarget.defaultColorOrder),
                                )
                                val footwellPkt = packets.lastOrNull()
                                if (footwellPkt != null && footwellPkt.isNotEmpty() && footwellPkt[0] == 0x7E.toByte()) {
                                    writeBytesSerialized(staleNode, footwellPkt, note = "KEEPALIVE-7E")
                                    val doneElapsed = SystemClock.elapsedRealtime()
                                    staleNode.lastFootwellKeepaliveMs = doneElapsed
                                    lastGlobalFootwellTxElapsedMs = doneElapsed
                                }
                                delay(45L)
                                continue
                            }
                        }
                    }
                }

                delay(18L)
            }
        }
    }

    private fun markPacketSent(node: BleNode, index: Int, packet: ByteArray, totalSize: Int) {
        val current = node.lastSentPackets
        val mutable = MutableList(totalSize) { i ->
            if (i == index) packet else current?.getOrNull(i) ?: ByteArray(0)
        }
        node.lastSentPackets = mutable
    }

    fun forceRefreshLive() {
        nodes.values.forEach { it.lastSentPackets = null }
        if (pendingLiveTarget.get() == null) {
            lastDispatchedTarget.get()?.let { pendingLiveTarget.compareAndSet(null, it) }
        }
        forceResendLive.set(true)
        liveSignalChannel.trySend(Unit)
    }

    /**
     * Queues power + brightness + initial color restoration strictly for specific newly connected
     * controller addresses without interrupting already-playing sibling controllers.
     */
    fun sendRestoreSequenceForAddresses(
        addresses: Set<String>,
        powerOn: Boolean,
        hwBrightness: Int,
        argb: Int,
        brightnessPercent: Int,
        defaultColorOrder: ColorOrder,
        pureLedCalibration: Boolean,
        stripBalancePercent: Int,
    ) {
        lastPowerOn = powerOn
        lastHwBrightness = hwBrightness.coerceIn(10, 100)
        if (powerOn) {
            lastDispatchedTarget.set(
                LiveColorTarget(
                    primaryArgb = argb,
                    secondaryArgb = argb,
                    dualZoneSplit = false,
                    brightnessPercent = brightnessPercent,
                    defaultColorOrder = defaultColorOrder,
                    pureLedCalibration = pureLedCalibration,
                    stripBalancePercent = stripBalancePercent,
                ),
            )
        }
        val targets = nodes.values
            .filter { it.status == BleConnectionStatus.CONNECTED && it.address in addresses }
            .sortedBy { it.address }
        if (targets.isEmpty()) return

        DiagnosticLogger.log("BLE", "Restaurando ${targets.size} controlador(es) nuevo(s) power=$powerOn br=$hwBrightness")
        val restoreNow = SystemClock.elapsedRealtime()
        targets.forEachIndexed { idx, node ->
            val profile = effectiveProfileFor(node)
            val order = effectiveColorOrderFor(node, defaultColorOrder)
            node.lastSentPackets = null
            node.consecutiveWriteFailures = 0
            node.consecutiveNoCb = 0
            node.hasSeenWriteCallback = false
            node.lastStripKeepaliveMs = if (powerOn) restoreNow + (idx * 1400L) else 0L
            node.lastFootwellKeepaliveMs = if (powerOn) restoreNow + (idx * 900L) else 0L
            node.pendingDelayedFootwellWakeElapsedMs = if (powerOn) restoreNow + 3200L + (idx * 900L) else 0L

            LedProtocol.buildPowerPackets(profile, powerOn).forEach { pkt ->
                controlChannel.trySend(node.address to pkt)
            }
            if (powerOn) {
                LedProtocol.buildBrightnessPackets(profile, hwBrightness).forEach { pkt ->
                    controlChannel.trySend(node.address to pkt)
                }
                val colorPkts = LedProtocol.buildColorPackets(
                    profile = profile,
                    stripArgb = argb,
                    footwellArgb = argb,
                    brightnessPercent = brightnessPercent,
                    colorOrder = order,
                    pureLedCalibration = pureLedCalibration,
                    stripBalancePercent = stripBalancePercent,
                    strip7bColorOrder = effectiveStrip7bOrderFor(node, defaultColorOrder),
                    footwell7eColorOrder = effectiveFootwell7eOrderFor(node, defaultColorOrder),
                )
                colorPkts.forEach { pkt -> controlChannel.trySend(node.address to pkt) }
            }
        }
    }

    fun sendPowerAll(on: Boolean) {
        lastPowerOn = on
        DiagnosticLogger.log("BLE", "sendPowerAll(on=$on)")
        pendingLiveTarget.set(null)
        if (!on) {
            lastDispatchedTarget.set(null)
        }
        nodes.values
            .filter { it.status == BleConnectionStatus.CONNECTED }
            .sortedBy { it.address }
            .forEach { node ->
                val profile = effectiveProfileFor(node)
                node.lastSentPackets = null
                node.lastStripKeepaliveMs = 0L
                node.lastFootwellKeepaliveMs = 0L
                node.pendingDelayedFootwellWakeElapsedMs = 0L
                LedProtocol.buildPowerPackets(profile, on).forEach { pkt ->
                    controlChannel.trySend(node.address to pkt)
                }
            }
    }

    fun sendControlPacketsAll(buildForProfile: (ProtocolProfile) -> List<ByteArray>) {
        nodes.values
            .filter { it.status == BleConnectionStatus.CONNECTED }
            .sortedBy { it.address }
            .forEach { node ->
                node.lastSentPackets = null
                buildForProfile(effectiveProfileFor(node)).forEach { pkt ->
                    controlChannel.trySend(node.address to pkt)
                }
            }
    }

    fun sendLiveColorAll(
        argb: Int,
        brightnessPercent: Int,
        colorOrder: ColorOrder,
        pureLedCalibration: Boolean,
        stripBalancePercent: Int = 65,
    ) {
        sendLiveColors(
            primaryArgb = argb,
            secondaryArgb = argb,
            dualZoneSplit = false,
            brightnessPercent = brightnessPercent,
            defaultColorOrder = colorOrder,
            pureLedCalibration = pureLedCalibration,
            stripBalancePercent = stripBalancePercent,
        )
    }

    fun sendLiveColors(
        primaryArgb: Int,
        secondaryArgb: Int,
        dualZoneSplit: Boolean,
        brightnessPercent: Int,
        defaultColorOrder: ColorOrder,
        pureLedCalibration: Boolean,
        stripBalancePercent: Int = 65,
    ) {
        if (nodes.values.none { it.status == BleConnectionStatus.CONNECTED }) return
        pendingLiveTarget.set(
            LiveColorTarget(
                primaryArgb = primaryArgb,
                secondaryArgb = secondaryArgb,
                dualZoneSplit = dualZoneSplit,
                brightnessPercent = brightnessPercent,
                defaultColorOrder = defaultColorOrder,
                pureLedCalibration = pureLedCalibration,
                stripBalancePercent = stripBalancePercent,
            )
        )
        liveSignalChannel.trySend(Unit)
    }

    fun sendTestFlashToDevice(
        address: String,
        defaultColorOrder: ColorOrder,
        pureLedCalibration: Boolean,
        stripBalancePercent: Int = 65,
    ) {
        val node = nodes[address] ?: return
        if (node.status != BleConnectionStatus.CONNECTED) return
        val profile = effectiveProfileFor(node)
        val order = effectiveColorOrderFor(node, defaultColorOrder)
        node.lastSentPackets = null
        DiagnosticLogger.log("BLE", "Test flash en ${node.name}($address)")
        LedProtocol.buildPowerPackets(profile, true).forEach { controlChannel.trySend(address to it) }
        LedProtocol.buildBrightnessPackets(profile, 100).forEach { controlChannel.trySend(address to it) }
        LedProtocol.buildColorPackets(
            profile = profile,
            stripArgb = 0xFF00E1FF.toInt(),
            footwellArgb = 0xFF00E1FF.toInt(),
            brightnessPercent = 100,
            colorOrder = order,
            pureLedCalibration = pureLedCalibration,
            stripBalancePercent = stripBalancePercent,
            strip7bColorOrder = effectiveStrip7bOrderFor(node, defaultColorOrder),
            footwell7eColorOrder = effectiveFootwell7eOrderFor(node, defaultColorOrder),
        ).forEach { controlChannel.trySend(address to it) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeBytesSerialized(node: BleNode, bytes: ByteArray, note: String = ""): Boolean {
        val isFootwellFrame = bytes.isNotEmpty() && bytes[0] == 0x7E.toByte()
        val primaryChar = node.writeChar ?: return false
        val secondaryChar = if (isFootwellFrame) node.footwellChar else null

        val primaryOk = writeToSingleCharacteristic(node, primaryChar, bytes, note)
        if (secondaryChar != null && secondaryChar !== primaryChar) {
            delay(65L)
            writeToSingleCharacteristic(node, secondaryChar, bytes, "$note-ALT")
        }
        return primaryOk
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeToSingleCharacteristic(
        node: BleNode,
        char: BluetoothGattCharacteristic,
        bytes: ByteArray,
        note: String,
    ): Boolean {
        gattWriteMutex.withLock {
            val currentGatt = node.gatt ?: return false
            if (!hasBleConnectPermission()) return false

            val writeType =
                if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
            val writeTypeLabel =
                if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) "NR" else "WR"
            val shortUuid = char.uuid.toString().takeIf { it.length >= 8 }?.substring(4, 8)?.uppercase() ?: "----"

            val deferred = CompletableDeferred<Boolean>()
            node.pendingWrite = deferred

            val start = SystemClock.elapsedRealtime()
            val queued = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    currentGatt.writeCharacteristic(char, bytes, writeType) ==
                        android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    char.writeType = writeType
                    @Suppress("DEPRECATION")
                    char.value = bytes
                    @Suppress("DEPRECATION")
                    currentGatt.writeCharacteristic(char)
                }
            }.getOrDefault(false)

            val hex = LedProtocol.toHexString(bytes)
            if (queued) {
                val timeoutMs = if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) 160L else 85L
                val cbResult = withTimeoutOrNull(timeoutMs) { deferred.await() }
                val doneAt = SystemClock.elapsedRealtime()
                node.pendingWrite = null
                node.lastWriteElapsedMs = doneAt

                node.lastTxHex = hex
                val elapsed = (doneAt - start).coerceAtLeast(1L)
                val ok = cbResult != false
                if (cbResult == true) {
                    node.hasSeenWriteCallback = true
                    node.consecutiveNoCb = 0
                    node.consecutiveWriteFailures = 0
                } else if (cbResult == null && node.hasSeenWriteCallback) {
                    node.consecutiveNoCb++
                }
                DiagnosticLogger.logTx(
                    deviceName = node.name,
                    address = node.address.takeLast(5),
                    charShortUuid = shortUuid,
                    writeTypeLabel = writeTypeLabel,
                    hex = hex,
                    latencyMs = elapsed,
                    statusOk = ok,
                    note = if (cbResult == null) "$note(NO_CB)" else note,
                )
                val isControl = note.startsWith("CTRL") || note.contains("KEEPALIVE")
                if (isControl || !ok || (doneAt - lastUiTxEmitElapsedMs) >= 350L) {
                    lastUiTxEmitElapsedMs = doneAt
                    _state.update { state ->
                        val updatedMap = state.devicesByAddress[node.address]?.let { existing ->
                            state.devicesByAddress + (node.address to existing.copy(lastTxHex = hex))
                        } ?: state.devicesByAddress
                        state.copy(
                            devicesByAddress = updatedMap,
                            lastTxHex = hex,
                            lastWriteLatencyMs = elapsed,
                        )
                    }
                }
                if (!ok || node.consecutiveNoCb >= 6) {
                    if (!ok) {
                        node.consecutiveWriteFailures++
                    }
                    if (node.consecutiveWriteFailures >= 3 || node.consecutiveNoCb >= 6) {
                        val addr = node.address
                        val nName = node.name
                        val reason = if (node.consecutiveNoCb >= 6) "NO_CB x6" else "3 fallos"
                        DiagnosticLogger.log("GATT", "$nName($addr) enlace 12V caído ($reason) -> reconectando", isError = true)
                        closeNodeInternal(addr, clearGattCache = true)
                        publishNodesState("$nName reiniciando enlace…")
                        scheduleImmediateRetryIfEligible(addr, nName)
                    } else {
                        delay(35L)
                    }
                } else if (cbResult == null) {
                    delay(35L)
                }
                return ok
            } else {
                node.pendingWrite = null
                node.consecutiveWriteFailures++
                val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                DiagnosticLogger.logTx(
                    deviceName = node.name,
                    address = node.address.takeLast(5),
                    charShortUuid = shortUuid,
                    writeTypeLabel = writeTypeLabel,
                    hex = hex,
                    latencyMs = elapsed,
                    statusOk = false,
                    note = "$note(QUEUE_FAIL)",
                )
                if (node.consecutiveWriteFailures >= 3) {
                    val addr = node.address
                    val nName = node.name
                    DiagnosticLogger.log("GATT", "$nName($addr) enlace 12V caído (QUEUE_FAIL x3) -> reconectando", isError = true)
                    closeNodeInternal(addr, clearGattCache = true)
                    publishNodesState("$nName reiniciando enlace…")
                    scheduleImmediateRetryIfEligible(addr, nName)
                }
                return false
            }
        }
    }

    fun shutdown() {
        stopScan()
        dispatchJob?.cancel()
        nodes.keys.toList().forEach { closeNodeInternal(it, immediateClose = true) }
    }
}
