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

    private class BleNode(
        val address: String,
        val name: String,
        var gatt: BluetoothGatt? = null,
        var writeChar: BluetoothGattCharacteristic? = null,
        var status: BleConnectionStatus = BleConnectionStatus.CONNECTING,
        var detectedProfile: ProtocolProfile = ProtocolProfile.LEDCAR_01,
        var activeCharUuid: String? = null,
        var lastTxHex: String? = null,
        var lastColorPackets: List<ByteArray>? = null,
        @Volatile var lastWriteElapsedMs: Long = 0L,
        @Volatile var pendingWrite: CompletableDeferred<Boolean>? = null,
        var connectTimeoutJob: Job? = null,
    )

    private val nodes = ConcurrentHashMap<String, BleNode>()
    private val manuallyDisconnectedAddresses = ConcurrentHashMap.newKeySet<String>()
    private val deviceProfileOverrides = ConcurrentHashMap<String, ProtocolProfile>()
    private val deviceColorOrderOverrides = ConcurrentHashMap<String, ColorOrder>()

    private val gattWriteMutex = Mutex()
    private val controlChannel = Channel<Pair<String, ByteArray>>(capacity = 64)
    private val liveBatchChannel = Channel<List<Pair<String, List<ByteArray?>>>>(capacity = Channel.CONFLATED)
    private var dispatchJob: Job? = null
    private var scanJob: Job? = null

    @Volatile
    private var ultraStableLongStrips: Boolean = true

    fun setUltraStableLongStrips(enabled: Boolean) {
        ultraStableLongStrips = enabled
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
        nodes.values.forEach { it.lastColorPackets = null }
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

    fun effectiveProfile(): ProtocolProfile {
        val selected = _state.value.selectedProfile
        return if (selected == ProtocolProfile.AUTO) _state.value.detectedProfile else selected
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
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
    fun connect(address: String, displayName: String? = null) {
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

        manuallyDisconnectedAddresses.remove(address)
        closeNodeInternal(address)

        val device: BluetoothDevice = try {
            bt.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            _state.update { it.copy(statusMessage = "Dirección MAC inválida") }
            return
        }

        val name = displayName ?: runCatching { device.name }.getOrNull() ?: "LEDCAR"
        val node = BleNode(
            address = address,
            name = name,
            status = BleConnectionStatus.CONNECTING,
            detectedProfile = LedProtocol.detectProfile(name, null),
        )
        nodes[address] = node
        DiagnosticLogger.log("BLE", "Conectando GATT a $name($address)…")
        publishNodesState()

        val callback = createGattCallback(address)
        node.gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, callback)
        }
        node.connectTimeoutJob = scope.launch {
            delay(10_000L)
            val current = nodes[address]
            if (current === node && current.status != BleConnectionStatus.CONNECTED) {
                DiagnosticLogger.log("BLE", "Timeout conexión $name($address) 10s", isError = true)
                closeNodeInternal(address)
                publishNodesState()
            }
        }
    }

    fun disconnect(address: String) {
        manuallyDisconnectedAddresses.add(address)
        closeNodeInternal(address)
        publishNodesState()
    }

    fun disconnectAll() {
        nodes.keys.toList().forEach { addr ->
            manuallyDisconnectedAddresses.add(addr)
            closeNodeInternal(addr)
        }
        publishNodesState()
    }

    @SuppressLint("MissingPermission")
    private fun closeNodeInternal(address: String) {
        val node = nodes.remove(address) ?: return
        node.connectTimeoutJob?.cancel()
        node.connectTimeoutJob = null
        node.pendingWrite?.complete(false)
        node.pendingWrite = null
        node.writeChar = null
        node.lastColorPackets = null
        val oldGatt = node.gatt
        node.gatt = null
        if (oldGatt != null && hasBleConnectPermission()) {
            runCatching {
                oldGatt.disconnect()
                oldGatt.close()
            }
        }
    }

    /**
     * Quick BLE advertisement warmup scan for TS10 car head units waking from sleep:
     * populates the Unisoc/Realtek BLE stack address cache so connectGatt succeeds reliably.
     */
    @SuppressLint("MissingPermission")
    suspend fun warmupScanBeforeReconnect(durationMs: Long = 2000L) {
        val bt = adapter ?: return
        if (!bt.isEnabled || !hasBleScanPermission() || _state.value.isScanning) return
        val scanner = bt.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val started = runCatching {
            scanner.startScan(null, settings, scanCallback)
            true
        }.getOrDefault(false)
        if (!started) return
        delay(durationMs)
        runCatching { scanner.stopScan(scanCallback) }
    }

    /**
     * Connects to a controller and waits briefly until GATT service discovery finishes
     * (or fails) so dual TS10 connections don't collide on Realtek/Unisoc BLE chips.
     */
    suspend fun connectSequential(address: String, displayName: String? = null, maxWaitMs: Long = 3500L) {
        connect(address, displayName)
        val deadline = SystemClock.elapsedRealtime() + maxWaitMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val st = nodes[address]?.status
            if (st == null || st == BleConnectionStatus.CONNECTED) break
            delay(120L)
        }
        delay(300L)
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
                runCatching {
                    // HIGH connection priority (11.25-15ms interval) ensures both controllers and zones react simultaneously
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    g.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val isErr = status != BluetoothGatt.GATT_SUCCESS && status != 0
                DiagnosticLogger.log(
                    "GATT",
                    "${node.name}($address) DISCONNECTED status=$status",
                    isError = isErr,
                )
                closeNodeInternal(address)
                publishNodesState(
                    if (isErr) {
                        "${node.name} desconectado (código $status)"
                    } else null
                )
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val node = nodes[address] ?: return
            if (node.gatt !== g) return

            if (status != BluetoothGatt.GATT_SUCCESS) {
                DiagnosticLogger.log("GATT", "${node.name}($address) onServicesDiscovered ERR status=$status", isError = true)
                closeNodeInternal(address)
                publishNodesState("Error GATT en ${node.name} ($status)")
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
            val props = chosen.properties
            val writeMode = if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) "NO_RSP" else "DEFAULT"
            node.connectTimeoutJob?.cancel()
            node.connectTimeoutJob = null
            node.writeChar = chosen
            node.activeCharUuid = uuidStr
            node.detectedProfile = LedProtocol.detectProfile(node.name, uuidStr)
            node.status = BleConnectionStatus.CONNECTED
            DiagnosticLogger.log(
                "GATT",
                "${node.name}($address) LISTO uuid=${uuidStr.take(8)} mode=$writeMode profile=${node.detectedProfile.id}",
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
     * 1) Sends only packets that actually changed per node (never floods unchanged 0x7E or 0x7B).
     * 2) Sends 0x7B strips to all controllers first, waits 75ms for LEDCAR-01 SPI/RF door-bridge
     *    settle, then sends 0x7E footwells to all.
     * 3) Drains stale live frames whenever a power/brightness control command is queued.
     */
    private fun startDispatchLoop() {
        dispatchJob?.cancel()
        dispatchJob = scope.launch {
            while (isActive) {
                val stable = ultraStableLongStrips
                val ctrlGapMs = if (stable) 95L else 70L
                val interControllerGapMs = if (stable) 8L else 5L
                val sameNodePhaseMinMs = if (stable) 32L else 22L
                val postBatchCooldownMs = if (stable) 68L else 35L

                val ctrl = controlChannel.tryReceive().getOrNull()
                if (ctrl != null) {
                    liveBatchChannel.tryReceive()
                    val (addr, bytes) = ctrl
                    val node = nodes[addr]
                    if (node != null && node.status == BleConnectionStatus.CONNECTED) {
                        writeBytesSerialized(node, bytes, note = "CTRL")
                        delay(ctrlGapMs)
                    }
                    continue
                }

                val batch = liveBatchChannel.tryReceive().getOrNull()
                if (batch != null && batch.isNotEmpty()) {
                    // Phase 1: push primary frames across all controllers in tight radio cadence
                    var sentPrimaryCount = 0
                    for ((addr, pkts) in batch) {
                        if (!isActive || pkts.isEmpty()) continue
                        val pkt0 = pkts[0] ?: continue
                        val node = nodes[addr] ?: continue
                        if (node.status != BleConnectionStatus.CONNECTED) continue
                        if (sentPrimaryCount > 0) delay(interControllerGapMs)
                        writeBytesSerialized(node, pkt0, note = "LIVE-P1")
                        sentPrimaryCount++
                    }

                    // Phase 2: push footwell (0x7E) frames as soon as each MCU finishes 0x7B SPI latch (~32ms)
                    val hasFootwellFrames = batch.any { it.second.size > 1 && it.second[1] != null }
                    if (hasFootwellFrames) {
                        var sentFootwellCount = 0
                        for ((addr, pkts) in batch) {
                            if (!isActive || pkts.size <= 1) continue
                            val pkt1 = pkts[1] ?: continue
                            val node = nodes[addr] ?: continue
                            if (node.status != BleConnectionStatus.CONNECTED) continue
                            val elapsedSinceP1 = SystemClock.elapsedRealtime() - node.lastWriteElapsedMs
                            val needWait = (sameNodePhaseMinMs - elapsedSinceP1).coerceAtLeast(0L)
                            if (needWait > 0L) {
                                delay(needWait)
                            } else if (sentFootwellCount > 0) {
                                delay(interControllerGapMs)
                            }
                            writeBytesSerialized(node, pkt1, note = "LIVE-P2")
                            sentFootwellCount++
                        }
                    }

                    delay(postBatchCooldownMs)
                    continue
                }

                delay(12L)
            }
        }
    }

    fun sendPowerAll(on: Boolean) {
        DiagnosticLogger.log("BLE", "sendPowerAll(on=$on)")
        nodes.values
            .filter { it.status == BleConnectionStatus.CONNECTED }
            .sortedBy { it.address }
            .forEach { node ->
                val profile = effectiveProfileFor(node)
                node.lastColorPackets = null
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
        val connectedNodes = nodes.values
            .filter { it.status == BleConnectionStatus.CONNECTED }
            .sortedBy { it.address }
        if (connectedNodes.isEmpty()) return

        val filteredBatch = mutableListOf<Pair<String, List<ByteArray?>>>()
        var anyChanged = false

        connectedNodes.forEachIndexed { idx, node ->
            val stripArgb = if (dualZoneSplit && connectedNodes.size > 1 && idx % 2 == 1) {
                secondaryArgb
            } else {
                primaryArgb
            }
            val footwellArgb = if (dualZoneSplit) {
                secondaryArgb
            } else {
                stripArgb
            }
            val packets = LedProtocol.buildColorPackets(
                profile = effectiveProfileFor(node),
                stripArgb = stripArgb,
                footwellArgb = footwellArgb,
                brightnessPercent = brightnessPercent,
                colorOrder = effectiveColorOrderFor(node, defaultColorOrder),
                pureLedCalibration = pureLedCalibration,
                stripBalancePercent = stripBalancePercent,
            )
            val prev = node.lastColorPackets
            val toSendForNode = packets.mapIndexed { i, pkt ->
                val prevPkt = prev?.getOrNull(i)
                if (prevPkt != null && prevPkt.contentEquals(pkt)) null else pkt
            }
            if (toSendForNode.any { it != null }) {
                anyChanged = true
                node.lastColorPackets = packets
                filteredBatch.add(node.address to toSendForNode)
            }
        }

        if (!anyChanged) return
        liveBatchChannel.trySend(filteredBatch)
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
        node.lastColorPackets = null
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
        ).forEach { controlChannel.trySend(address to it) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeBytesSerialized(node: BleNode, bytes: ByteArray, note: String = "") {
        gattWriteMutex.withLock {
            val currentGatt = node.gatt ?: return
            val char = node.writeChar ?: return
            if (!hasBleConnectPermission()) return

            val writeType =
                if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
            val writeTypeLabel =
                if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) "NR" else "WR"
            val shortUuid = node.activeCharUuid?.takeIf { it.length >= 8 }?.substring(4, 8)?.uppercase() ?: "----"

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
                val timeoutMs = if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) 95L else 18L
                val cbResult = withTimeoutOrNull(timeoutMs) { deferred.await() }
                node.pendingWrite = null
                node.lastWriteElapsedMs = SystemClock.elapsedRealtime()

                node.lastTxHex = hex
                val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                val ok = cbResult != false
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
            } else {
                node.pendingWrite = null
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
            }
        }
    }

    fun shutdown() {
        stopScan()
        dispatchJob?.cancel()
        nodes.keys.toList().forEach { closeNodeInternal(it) }
    }
}
