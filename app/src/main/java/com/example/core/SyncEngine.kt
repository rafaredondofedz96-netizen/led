package com.example.core

import android.app.ActivityOptions
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.ble.BleUiState
import com.example.ble.ColorOrder
import com.example.ble.LedProtocol
import com.example.ble.ProtocolProfile
import com.example.ble.SymphonyBleManager
import com.example.data.CoverSyncStyle
import com.example.data.PrefsStore
import com.example.data.PulseWaveform
import com.example.data.SavedAppPrefs
import com.example.service.SymphonySyncService
import com.example.spotify.AlbumPaletteExtractor
import com.example.spotify.CoverPalette
import com.example.spotify.SpotifyRepository
import com.example.spotify.SpotifyTrack
import com.example.spotify.TrackBeatAnalyzer
import com.example.spotify.TrackBeatData
import com.example.spotify.TrackPollResult
import com.example.update.GitHubUpdateChecker
import com.example.update.UpdateCheckState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

data class LivePlaybackState(
    val track: SpotifyTrack? = null,
    val palette: CoverPalette = CoverPalette.Default,
    val activePaletteSlot: Int = 0,
    val liveLedArgb: Int = 0xFF00E1FF.toInt(),
    val liveBrightnessPercent: Int = 85,
    val detectedBpm: Float? = null,
    val beatSourceLabel: String? = null,
    val beatData: TrackBeatData? = null,
    val spotifyStatusMessage: String? = null,
    val isAuthBusy: Boolean = false,
    val authFeedback: String? = null,
    val authError: String? = null,
    val isRadioButtonLedSupported: Boolean = false,
    val isResettingControllers: Boolean = false,
    val isRunningColorTest: Boolean = false,
)

class SyncEngine(
    private val appContext: Context,
    val prefsStore: PrefsStore,
    val bleManager: SymphonyBleManager,
    val spotifyRepository: SpotifyRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val wakePrefs by lazy {
        appContext.getSharedPreferences("symphony_wake_state", Context.MODE_PRIVATE)
    }

    private val lockPrefs by lazy {
        appContext.getSharedPreferences("symphony_effect_lock", Context.MODE_PRIVATE)
    }

    private val _prefs = MutableStateFlow(applyLockOverrides(SavedAppPrefs()))
    val prefs: StateFlow<SavedAppPrefs> = _prefs.asStateFlow()

    val bleState: StateFlow<BleUiState> = bleManager.state

    private val _playback = MutableStateFlow(LivePlaybackState())
    val playback: StateFlow<LivePlaybackState> = _playback.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val updateState: StateFlow<UpdateCheckState> = _updateState.asStateFlow()

    private var pollJob: Job? = null
    private var beatLookupJob: Job? = null
    private var animationJob: Job? = null
    private var reconnectJob: Job? = null
    private var restoreConfigJob: Job? = null
    private var retryLaunchJob: Job? = null
    private var visibilityConfirmJob: Job? = null
    private var brightnessControlJob: Job? = null
    private var lastSentHwBrightness: Int = -1
    private var lastTrackKey: String? = null
    private var lastCoverUrl: String? = null
    private var autoConnectAttempted = false
    private var initialColorRestored = false
    private var prevConnectedAddresses: Set<String> = emptySet()

    @Volatile
    private var isActivityVisible: Boolean = false

    @Volatile
    private var wasBluetoothOff: Boolean = false

    @Volatile
    private var autoOpenHandledForCurrentWake: Boolean = false

    @Volatile
    private var bootAutoMinimizeConsumed: Boolean = false

    @Volatile
    private var lastScreenOffElapsedMs: Long = 0L

    @Volatile
    private var lastAutoLaunchElapsedMs: Long = 0L

    @Volatile
    private var lastBtOnHandledElapsedMs: Long = 0L

    private fun applyLockOverrides(base: SavedAppPrefs): SavedAppPrefs {
        val lp = lockPrefs
        return base.copy(
            coverSyncStyle = if (lp.contains("cover_sync_style")) {
                CoverSyncStyle.fromId(lp.getString("cover_sync_style", base.coverSyncStyle.id))
            } else base.coverSyncStyle,
            pulseWaveform = if (lp.contains("pulse_waveform")) {
                PulseWaveform.fromId(lp.getString("pulse_waveform", base.pulseWaveform.id))
            } else base.pulseWaveform,
            flowThreeColors = if (lp.contains("flow_three_colors")) {
                lp.getBoolean("flow_three_colors", base.flowThreeColors)
            } else base.flowThreeColors,
            flowPulseDepth = if (lp.contains("flow_pulse_depth")) {
                lp.getInt("flow_pulse_depth", base.flowPulseDepth).coerceIn(0, 65)
            } else base.flowPulseDepth,
            syncBeatToMusic = if (lp.contains("sync_beat_to_music")) {
                lp.getBoolean("sync_beat_to_music", base.syncBeatToMusic)
            } else base.syncBeatToMusic,
            beatHalfTime = if (lp.contains("beat_half_time")) {
                lp.getBoolean("beat_half_time", base.beatHalfTime)
            } else base.beatHalfTime,
            transitionSpeed = if (lp.contains("transition_speed")) {
                lp.getInt("transition_speed", base.transitionSpeed).coerceIn(5, 100)
            } else base.transitionSpeed,
            colorSmoothingSpeed = if (lp.contains("color_smoothing_speed")) {
                lp.getInt("color_smoothing_speed", base.colorSmoothingSpeed).coerceIn(5, 100)
            } else base.colorSmoothingSpeed,
            pulseMinBrightness = if (lp.contains("pulse_min_brightness")) {
                lp.getInt("pulse_min_brightness", base.pulseMinBrightness).coerceIn(0, 75)
            } else base.pulseMinBrightness,
            brightness = if (lp.contains("brightness")) {
                lp.getInt("brightness", base.brightness).coerceIn(10, 100)
            } else base.brightness,
            syncEnabled = if (lp.contains("sync_enabled")) {
                lp.getBoolean("sync_enabled", base.syncEnabled)
            } else base.syncEnabled,
            powerOn = if (lp.contains("power_on")) {
                lp.getBoolean("power_on", base.powerOn)
            } else base.powerOn,
            manualColorArgb = if (lp.contains("manual_color")) {
                lp.getInt("manual_color", base.manualColorArgb)
            } else base.manualColorArgb,
            lastLiveLedArgb = if (lp.contains("last_live_led")) {
                lp.getInt("last_live_led", base.lastLiveLedArgb)
            } else base.lastLiveLedArgb,
            autoOpenOnCarStart = if (lp.contains("auto_open_on_car_start")) {
                lp.getBoolean("auto_open_on_car_start", base.autoOpenOnCarStart)
            } else base.autoOpenOnCarStart,
            autoMinimizeAfterCarConnect = if (lp.contains("auto_minimize_after_connect")) {
                lp.getBoolean("auto_minimize_after_connect", base.autoMinimizeAfterCarConnect)
            } else base.autoMinimizeAfterCarConnect,
            autoConnectBle = if (lp.contains("auto_connect_ble")) {
                lp.getBoolean("auto_connect_ble", base.autoConnectBle)
            } else base.autoConnectBle,
            autoEnableBluetooth = if (lp.contains("auto_enable_bt")) {
                lp.getBoolean("auto_enable_bt", base.autoEnableBluetooth)
            } else base.autoEnableBluetooth,
            syncRadioButtonColor = if (lp.contains("sync_radio_button_color")) {
                lp.getBoolean("sync_radio_button_color", base.syncRadioButtonColor)
            } else base.syncRadioButtonColor,
            pureLedCalibration = if (lp.contains("pure_led_cal")) {
                lp.getBoolean("pure_led_cal", base.pureLedCalibration)
            } else base.pureLedCalibration,
            stripBalancePercent = if (lp.contains("strip_balance_percent")) {
                lp.getInt("strip_balance_percent", base.stripBalancePercent).coerceIn(0, 100)
            } else base.stripBalancePercent,
            ultraStableLongStrips = if (lp.contains("ultra_stable_long_strips")) {
                lp.getBoolean("ultra_stable_long_strips", base.ultraStableLongStrips)
            } else base.ultraStableLongStrips,
            colorOrder = if (lp.contains("color_order")) {
                ColorOrder.fromId(lp.getString("color_order", base.colorOrder.id))
            } else base.colorOrder,
            strip7bColorOrder = if (lp.contains("strip_7b_color_order")) {
                lp.getString("strip_7b_color_order", null)?.takeIf { it.isNotBlank() }?.let(ColorOrder::fromId)
            } else base.strip7bColorOrder,
            footwell7eColorOrder = if (lp.contains("footwell_7e_color_order")) {
                lp.getString("footwell_7e_color_order", null)?.takeIf { it.isNotBlank() }?.let(ColorOrder::fromId)
            } else base.footwell7eColorOrder,
            protocolId = if (lp.contains("protocol_id")) {
                lp.getString("protocol_id", base.protocolId) ?: base.protocolId
            } else base.protocolId,
        )
    }

    private fun seedMissingLockKeysFrom(saved: SavedAppPrefs) {
        val lp = lockPrefs
        val editor = lp.edit()
        var dirty = false
        if (!lp.contains("cover_sync_style")) {
            editor.putString("cover_sync_style", saved.coverSyncStyle.id); dirty = true
        }
        if (!lp.contains("pulse_waveform")) {
            editor.putString("pulse_waveform", saved.pulseWaveform.id); dirty = true
        }
        if (!lp.contains("flow_three_colors")) {
            editor.putBoolean("flow_three_colors", saved.flowThreeColors); dirty = true
        }
        if (!lp.contains("sync_beat_to_music")) {
            editor.putBoolean("sync_beat_to_music", saved.syncBeatToMusic); dirty = true
        }
        if (!lp.contains("beat_half_time")) {
            editor.putBoolean("beat_half_time", saved.beatHalfTime); dirty = true
        }
        if (!lp.contains("auto_open_on_car_start")) {
            editor.putBoolean("auto_open_on_car_start", saved.autoOpenOnCarStart); dirty = true
        }
        if (!lp.contains("auto_minimize_after_connect")) {
            editor.putBoolean("auto_minimize_after_connect", saved.autoMinimizeAfterCarConnect); dirty = true
        }
        if (!lp.contains("sync_radio_button_color")) {
            editor.putBoolean("sync_radio_button_color", saved.syncRadioButtonColor); dirty = true
        }
        if (dirty) editor.apply()
    }

    init {
        DiagnosticLogger.log(
            "SYNC",
            "SyncEngine iniciado (uptime=${SystemClock.elapsedRealtime()}ms efecto=${_prefs.value.coverSyncStyle.id})",
        )
        // Probe /sys/class/tw/misc/led support off the main thread for TS10 radio button sync.
        scope.launch(Dispatchers.IO) {
            val supported = Ts10PanelLedController.isSupported(forceRecheck = true)
            _playback.update { it.copy(isRadioButtonLedSupported = supported) }
            if (supported) {
                val cur = _prefs.value
                if (cur.powerOn && cur.syncRadioButtonColor) {
                    val color = if (cur.syncEnabled) _playback.value.liveLedArgb else cur.manualColorArgb
                    Ts10PanelLedController.applyColorAsync(scope, color, force = true, note = "BOOT")
                }
            }
        }
        scope.launch {
            prefsStore.prefsFlow.collectLatest { rawSaved ->
                seedMissingLockKeysFrom(rawSaved)
                val saved = applyLockOverrides(rawSaved)
                _prefs.value = saved
                bleManager.setSelectedProfile(ProtocolProfile.fromId(saved.protocolId))
                bleManager.setDeviceOverrides(saved.deviceProfiles, saved.deviceColorOrders)
                bleManager.setChannelColorOrderOverrides(saved.strip7bColorOrder, saved.footwell7eColorOrder)
                bleManager.setUltraStableLongStrips(saved.ultraStableLongStrips)

                if (!initialColorRestored) {
                    initialColorRestored = true
                    if (_playback.value.track == null) {
                        val restoredArgb = if (saved.syncEnabled) {
                            saved.lastLiveLedArgb
                        } else {
                            saved.manualColorArgb
                        }
                        _playback.update { it.copy(liveLedArgb = restoredArgb) }
                    }
                }

                if (saved.autoEnableBluetooth && !bleState.value.isBluetoothEnabled) {
                    bleManager.tryAutoEnableBluetooth()
                }

                if (!autoConnectAttempted &&
                    saved.autoConnectBle &&
                    saved.savedBleDevices.isNotEmpty() &&
                    bleManager.hasBleConnectPermission()
                ) {
                    autoConnectAttempted = true
                    connectAllSavedDevicesStaggered(saved)
                }

                ensureLoopsState(saved)
            }
        }

        scope.launch {
            bleState.collect { ble ->
                val currentConnected = ble.connectedDevices.map { it.address }.toSet()
                val newlyConnected = currentConnected - prevConnectedAddresses
                prevConnectedAddresses = currentConnected

                if (newlyConnected.isNotEmpty()) {
                    val saved = _prefs.value
                    DiagnosticLogger.log("BLE", "Controladores conectados: ${newlyConnected.joinToString()}")
                    restoreConfigJob?.cancel()
                    restoreConfigJob = scope.launch {
                        // Always keep hardware brightness at 100% headroom so RGB scaling happens
                        // exactly once (prevents 40%x40%=16% double dimming and low-PWM strip glitches).
                        val hwBrightness = 100
                        lastSentHwBrightness = hwBrightness
                        val targetColor = when {
                            saved.syncEnabled -> if (_playback.value.track != null) _playback.value.liveLedArgb else saved.lastLiveLedArgb
                            else -> saved.manualColorArgb
                        }
                        bleManager.sendRestoreSequenceForAddresses(
                            addresses = newlyConnected,
                            powerOn = saved.powerOn,
                            hwBrightness = hwBrightness,
                            argb = targetColor,
                            brightnessPercent = saved.brightness,
                            defaultColorOrder = saved.colorOrder,
                            pureLedCalibration = saved.pureLedCalibration,
                            stripBalancePercent = saved.stripBalancePercent,
                        )
                    }
                    syncForegroundServiceState()
                }

                val saved = _prefs.value
                val hasDisconnectedSaved = saved.savedBleDevices.any { dev ->
                    !bleManager.isManuallyDisconnected(dev.address) &&
                        ble.devicesByAddress[dev.address]?.status == null
                }
                if (saved.autoConnectBle && ble.isBluetoothEnabled && hasDisconnectedSaved) {
                    scheduleAutoReconnectIfNeeded(aggressiveCarStart = false)
                }
            }
        }
    }

    private suspend fun restoreSavedConfigurationToControllers(saved: SavedAppPrefs) {
        bleManager.sendPowerAll(saved.powerOn)
        if (!saved.powerOn) return

        delay(520L)
        // Always keep hardware brightness at 100% headroom so RGB scaling happens
        // strictly once across all modes (eliminates double dimming and color skew at low brightness).
        val hwBrightness = 100
        lastSentHwBrightness = hwBrightness
        bleManager.setKnownHwBrightness(hwBrightness)
        bleManager.sendControlPacketsAll { profile ->
            LedProtocol.buildBrightnessPackets(profile, hwBrightness)
        }
        delay(280L)

        val targetColor = when {
            saved.syncEnabled -> if (_playback.value.track != null) _playback.value.liveLedArgb else saved.lastLiveLedArgb
            else -> saved.manualColorArgb
        }
        sendColorWithPrefs(targetColor, saved)
        bleManager.forceRefreshLive()
    }

    private fun connectAllSavedDevicesStaggered(saved: SavedAppPrefs = _prefs.value) {
        scope.launch {
            bleManager.refreshAdapterState()
            if (!bleState.value.isBluetoothEnabled && saved.autoEnableBluetooth) {
                bleManager.tryAutoEnableBluetooth()
                delay(1200L)
                bleManager.refreshAdapterState()
            }
            if (!bleState.value.isBluetoothEnabled || !bleManager.hasBleConnectPermission()) {
                scheduleAutoReconnectIfNeeded(aggressiveCarStart = true)
                return@launch
            }
            val devices = saved.savedBleDevices
                .filter { !bleManager.isManuallyDisconnected(it.address) }
                .map { it.address to it.name }
            if (devices.isEmpty()) return@launch

            bleManager.connectSavedBatchSequential(devices, warmupMs = 1600L)
            scheduleAutoReconnectIfNeeded(aggressiveCarStart = true)
        }
    }

    private fun scheduleAutoReconnectIfNeeded(aggressiveCarStart: Boolean) {
        val saved = _prefs.value
        if (!saved.autoConnectBle ||
            saved.savedBleDevices.isEmpty() ||
            !bleManager.hasBleConnectPermission()
        ) {
            return
        }
        if (aggressiveCarStart) {
            reconnectJob?.cancel()
            reconnectJob = null
        } else if (reconnectJob?.isActive == true) {
            return
        }
        reconnectJob = scope.launch {
            val steps = if (aggressiveCarStart) {
                listOf(2500L, 4000L, 6000L, 8000L, 10_000L, 12_000L)
            } else {
                listOf(3500L, 5000L, 7000L, 10_000L, 12_000L)
            }
            var stepIdx = 0
            while (isActive) {
                val waitMs = steps[stepIdx.coerceAtMost(steps.lastIndex)]
                delay(waitMs)
                stepIdx++

                val currentSaved = _prefs.value
                if (!currentSaved.autoConnectBle || !bleManager.hasBleConnectPermission()) break
                bleManager.refreshAdapterState()
                if (!bleState.value.isBluetoothEnabled) {
                    if (currentSaved.autoEnableBluetooth) {
                        bleManager.tryAutoEnableBluetooth()
                    }
                    continue
                }

                val currentBle = bleState.value
                val pending = currentSaved.savedBleDevices
                    .filter { dev ->
                        !bleManager.isManuallyDisconnected(dev.address) &&
                            currentBle.devicesByAddress[dev.address] == null
                    }
                    .map { it.address to it.name }
                if (pending.isEmpty()) break

                bleManager.connectSavedBatchSequential(
                    devices = pending,
                    warmupMs = 2400L,
                    fromAutoReconnect = true,
                )
            }
        }
    }

    private fun ensureLoopsState(saved: SavedAppPrefs) {
        val shouldPollSpotify = saved.isSpotifyLoggedIn && saved.syncEnabled
        if (shouldPollSpotify && pollJob?.isActive != true) {
            startSpotifyPollingLoop()
        } else if (!shouldPollSpotify) {
            pollJob?.cancel()
            pollJob = null
        }

        val shouldRunSmoothSync = saved.powerOn
        if (shouldRunSmoothSync && animationJob?.isActive != true) {
            startCoverAnimationLoop()
        } else if (!shouldRunSmoothSync) {
            animationJob?.cancel()
            animationJob = null
        }

        syncForegroundServiceState()
    }

    private fun sendColorWithPrefs(argb: Int, saved: SavedAppPrefs = _prefs.value) {
        bleManager.sendLiveColorAll(
            argb = argb,
            brightnessPercent = saved.brightness,
            colorOrder = saved.colorOrder,
            pureLedCalibration = saved.pureLedCalibration,
            stripBalancePercent = saved.stripBalancePercent,
        )
    }

    private fun trackStorageKey(track: SpotifyTrack?): String? {
        track ?: return null
        return track.id.takeIf { it.isNotBlank() } ?: "${track.title}|${track.artist}"
    }

    private fun startSpotifyPollingLoop() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val saved = _prefs.value
                if (!saved.isSpotifyLoggedIn || !saved.syncEnabled) break

                when (val result = spotifyRepository.fetchCurrentlyPlaying()) {
                    is TrackPollResult.Playing -> {
                        val track = result.track
                        val key = "${track.id}|${track.coverThumbUrl.orEmpty()}"
                        val isNewTrack = key != lastTrackKey

                        var updatedPalette = _playback.value.palette
                        var updatedSlot = _playback.value.activePaletteSlot
                        var updatedBeatData = _playback.value.beatData
                        if (isNewTrack) {
                            lastTrackKey = key
                            updatedBeatData = null
                            val coverUrl = track.coverThumbUrl ?: track.coverLargeUrl
                            if (!coverUrl.isNullOrBlank() && coverUrl != lastCoverUrl) {
                                lastCoverUrl = coverUrl
                                updatedPalette = spotifyRepository.extractPaletteFromCoverUrl(coverUrl)
                            }
                            val tKey = trackStorageKey(track)
                            updatedSlot = if (tKey != null) (saved.trackColorSlots[tKey] ?: 0) else 0
                            val chosenColor = updatedPalette.colorForSlot(updatedSlot)
                            prefsStore.setLastLiveLedArgb(chosenColor)
                            DiagnosticLogger.log(
                                "COLOR",
                                "Track '${track.title}' slot=$updatedSlot -> " +
                                    "P=${hex6(updatedPalette.primaryArgb)} " +
                                    "S=${hex6(updatedPalette.secondaryArgb)} " +
                                    "A=${hex6(updatedPalette.accentArgb)}",
                            )

                            beatLookupJob?.cancel()
                            beatLookupJob = scope.launch {
                                val resolvedBeat = spotifyRepository.fetchTrackBeatData(track)
                                if (lastTrackKey == key && resolvedBeat != null) {
                                    DiagnosticLogger.log(
                                        "COLOR",
                                        "BPM '${track.title}' -> ${resolvedBeat.bpm.roundToInt()} BPM (${resolvedBeat.sourceLabel}, beats=${resolvedBeat.beatStartsMs.size})",
                                    )
                                    _playback.update { st ->
                                        if (st.track?.id == track.id) {
                                            st.copy(
                                                beatData = resolvedBeat,
                                                detectedBpm = resolvedBeat.bpm,
                                                beatSourceLabel = resolvedBeat.sourceLabel,
                                            )
                                        } else st
                                    }
                                }
                            }
                        }

                        _playback.update {
                            it.copy(
                                track = track,
                                palette = updatedPalette,
                                activePaletteSlot = updatedSlot,
                                beatData = if (isNewTrack) updatedBeatData else it.beatData,
                                detectedBpm = if (isNewTrack) updatedBeatData?.bpm else it.detectedBpm,
                                beatSourceLabel = if (isNewTrack) updatedBeatData?.sourceLabel else it.beatSourceLabel,
                                spotifyStatusMessage = if (track.isPlaying) null else "En pausa en Spotify",
                            )
                        }

                        delay(saved.pollIntervalMs)
                    }

                    TrackPollResult.NothingPlaying -> {
                        beatLookupJob?.cancel()
                        _playback.update {
                            it.copy(
                                track = null,
                                beatData = null,
                                detectedBpm = null,
                                beatSourceLabel = null,
                                spotifyStatusMessage = "Nada reproduciéndose en Spotify",
                            )
                        }
                        delay((saved.pollIntervalMs * 2L).coerceAtLeast(2500L))
                    }

                    is TrackPollResult.RateLimited -> {
                        _playback.update {
                            it.copy(spotifyStatusMessage = "Límite temporal de Spotify, reintentando…")
                        }
                        delay(result.retryAfterMs)
                    }

                    is TrackPollResult.Error -> {
                        _playback.update {
                            it.copy(spotifyStatusMessage = result.message)
                        }
                        delay(if (result.requiresReauth) 5000L else 2500L)
                    }
                }
            }
        }
    }

    private data class SongColorSpec(
        val primaryArgb: Int,
        val secondaryArgb: Int,
        val accentArgb: Int,
        val selectedArgb: Int,
    )

    private data class StyleColorFrame(
        val pureColorArgb: Int,
        val transitionFadeFactor: Float,
    )

    private fun computeStyleFrame(
        spec: SongColorSpec,
        style: CoverSyncStyle,
        phase: Float,
        flowThreeColors: Boolean,
        flowPulseDepthPercent: Int,
    ): StyleColorFrame = when (style) {
        CoverSyncStyle.LATIDO, CoverSyncStyle.FIJO -> StyleColorFrame(spec.selectedArgb, 1f)
        CoverSyncStyle.FLUJO_SUAVE -> {
            // Gently dip intensity around every color switch in Flujo Suave to avoid harsh jumps.
            // Respects flowPulseDepth == 0 by keeping a subtle 22% minimum softening on distant hues.
            val depthNorm = (flowPulseDepthPercent / 100f).coerceIn(0f, 0.72f)
            val closeFloor = (1f - depthNorm * 0.60f).coerceIn(0.45f, 1f)
            val distantFloor = if (depthNorm <= 0f) 0.35f else (1f - depthNorm * 1.15f).coerceIn(0.18f, 0.65f)
            if (flowThreeColors) {
                val seg = (phase * 3f) % 3f
                val idx = seg.toInt()
                val localT = (seg - idx).coerceIn(0f, 1f)
                val (a, b) = when (idx) {
                    0 -> spec.primaryArgb to spec.secondaryArgb
                    1 -> spec.secondaryArgb to spec.accentArgb
                    else -> spec.accentArgb to spec.primaryArgb
                }
                val blend = AlbumPaletteExtractor.blendWithVelvetFade(
                    startArgb = a,
                    endArgb = b,
                    fraction = localT,
                    closeMinBrightness = closeFloor,
                    distantMinBrightness = distantFloor,
                )
                StyleColorFrame(blend.pureColorArgb, blend.brightnessFactor)
            } else {
                val seg = (phase * 2f) % 2f
                val localT = (seg - seg.toInt()).coerceIn(0f, 1f)
                val (a, b) = if (seg.toInt() == 0) {
                    spec.primaryArgb to spec.secondaryArgb
                } else {
                    spec.secondaryArgb to spec.primaryArgb
                }
                val blend = AlbumPaletteExtractor.blendWithVelvetFade(
                    startArgb = a,
                    endArgb = b,
                    fraction = localT,
                    closeMinBrightness = closeFloor,
                    distantMinBrightness = distantFloor,
                )
                StyleColorFrame(blend.pureColorArgb, blend.brightnessFactor)
            }
        }
    }

    /**
     * Silky-smooth deterministic color-transition & Latido/Flujo engine:
     * - Fades intensity DOWN -> swaps color smoothly in the dim valley -> fades intensity UP
     *   during song/color changes and Flujo Suave transitions (single brightness envelope, zero flashes).
     * - Minimum transition duration (>= 3.0s) guarantees 7-20 BLE frames even at 100% slider speed.
     */
    private fun startCoverAnimationLoop() {
        animationJob?.cancel()
        animationJob = scope.launch {
            var phase = 0f
            val initPb = _playback.value
            val initSpec = SongColorSpec(
                primaryArgb = initPb.liveLedArgb,
                secondaryArgb = initPb.palette.secondaryArgb,
                accentArgb = initPb.palette.accentArgb,
                selectedArgb = initPb.liveLedArgb,
            )
            var fromSpec = initSpec
            var toSpec = initSpec

            var transitionProgress = 1f
            var lastTickElapsedMs = SystemClock.elapsedRealtime()
            var lastSentPrimary = 0
            var lastSentBrightness = -1f
            var lastConnectedCount = 0
            var hasSentInitial = false

            while (isActive) {
                val saved = _prefs.value
                if (!saved.powerOn) {
                    break
                }

                val nowMs = SystemClock.elapsedRealtime()
                val dtMs = (nowMs - lastTickElapsedMs).coerceIn(16L, 450L)
                lastTickElapsedMs = nowMs

                val pal = _playback.value.palette
                val hasTrack = _playback.value.track != null
                val chosenSlot = _playback.value.activePaletteSlot

                val targetSpec = if (saved.syncEnabled) {
                    // Only fall back to lastLiveLedArgb before any song has played in this session;
                    // brief NothingPlaying glitches during track skips keep current palette rock-solid.
                    val useSessionBootColor = !hasTrack && lastTrackKey == null
                    if (useSessionBootColor) {
                        SongColorSpec(
                            primaryArgb = saved.lastLiveLedArgb,
                            secondaryArgb = pal.secondaryArgb,
                            accentArgb = pal.accentArgb,
                            selectedArgb = saved.lastLiveLedArgb,
                        )
                    } else {
                        SongColorSpec(
                            primaryArgb = pal.primaryArgb,
                            secondaryArgb = pal.secondaryArgb,
                            accentArgb = pal.accentArgb,
                            selectedArgb = pal.colorForSlot(chosenSlot),
                        )
                    }
                } else {
                    SongColorSpec(
                        primaryArgb = saved.manualColorArgb,
                        secondaryArgb = shiftHueNeon(saved.manualColorArgb, 55f),
                        accentArgb = shiftHueNeon(saved.manualColorArgb, -55f),
                        selectedArgb = saved.manualColorArgb,
                    )
                }

                if (targetSpec != toSpec) {
                    val prevEased = transitionProgress.coerceIn(0f, 1f)
                    fromSpec = if (transitionProgress < 1f && fromSpec != toSpec) {
                        SongColorSpec(
                            primaryArgb = AlbumPaletteExtractor.blendWithVelvetFade(fromSpec.primaryArgb, toSpec.primaryArgb, prevEased).pureColorArgb,
                            secondaryArgb = AlbumPaletteExtractor.blendWithVelvetFade(fromSpec.secondaryArgb, toSpec.secondaryArgb, prevEased).pureColorArgb,
                            accentArgb = AlbumPaletteExtractor.blendWithVelvetFade(fromSpec.accentArgb, toSpec.accentArgb, prevEased).pureColorArgb,
                            selectedArgb = AlbumPaletteExtractor.blendWithVelvetFade(fromSpec.selectedArgb, toSpec.selectedArgb, prevEased).pureColorArgb,
                        )
                    } else {
                        toSpec
                    }
                    toSpec = targetSpec
                    transitionProgress = 0f
                }

                if (transitionProgress < 1f) {
                    val durationMs = computeTransitionDurationMs(saved.colorSmoothingSpeed)
                    // Cap dt step so temporary coroutine/BLE stalls never jump the transition forward
                    val transitionDtMs = dtMs.coerceAtMost(220L)
                    transitionProgress = (transitionProgress + (transitionDtMs / durationMs)).coerceIn(0f, 1f)
                }
                val easedT = transitionProgress.coerceIn(0f, 1f)

                val isIdleFijo = saved.coverSyncStyle == CoverSyncStyle.FIJO && transitionProgress >= 1f
                val stepMs = when {
                    isIdleFijo -> 220L
                    saved.coverSyncStyle == CoverSyncStyle.FIJO -> 125L
                    saved.coverSyncStyle == CoverSyncStyle.LATIDO && saved.ultraStableLongStrips -> 155L
                    saved.coverSyncStyle == CoverSyncStyle.LATIDO -> 110L
                    saved.ultraStableLongStrips -> 165L
                    else -> 125L
                }

                val isZeroFloor = saved.pulseMinBrightness == 0
                val minFloor = if (isZeroFloor) 0f else (saved.pulseMinBrightness / 100f).coerceIn(0.12f, 0.75f)
                val maxBrightness = saved.brightness.toFloat().coerceIn(10f, 100f)
                val activeTrack = _playback.value.track
                val activeBeatData = _playback.value.beatData
                val isPlaying = activeTrack?.isPlaying != false

                val isMusicBeatSynced = saved.coverSyncStyle == CoverSyncStyle.LATIDO &&
                    saved.syncBeatToMusic &&
                    activeTrack != null &&
                    activeTrack.isPlaying &&
                    activeBeatData != null &&
                    activeBeatData.bpm > 30f

                val effectivePhase = if (isMusicBeatSynced && activeTrack != null && activeBeatData != null) {
                    val liveSongPosMs = activeTrack.progressMs +
                        (nowMs - activeTrack.fetchedAtElapsedMs).coerceAtLeast(0L)
                    // Protect BLE (~6 Hz) from strobing on high-BPM tracks even if 1x was previously saved
                    val safeHalfTime = saved.beatHalfTime || activeBeatData.bpm >= 104f
                    TrackBeatAnalyzer.computeBeatPhase(liveSongPosMs, activeBeatData, safeHalfTime)
                } else {
                    phase
                }
                if (isMusicBeatSynced) {
                    phase = effectivePhase
                }

                val toFrame = computeStyleFrame(
                    spec = toSpec,
                    style = saved.coverSyncStyle,
                    phase = effectivePhase,
                    flowThreeColors = saved.flowThreeColors,
                    flowPulseDepthPercent = saved.flowPulseDepth,
                )
                val (outPrimary, songFadeFactor) = if (easedT >= 1f || fromSpec == toSpec) {
                    toFrame.pureColorArgb to 1f
                } else {
                    val fromFrame = computeStyleFrame(
                        spec = fromSpec,
                        style = saved.coverSyncStyle,
                        phase = effectivePhase,
                        flowThreeColors = saved.flowThreeColors,
                        flowPulseDepthPercent = saved.flowPulseDepth,
                    )
                    // Keep effective absolute brightness diode-safe (>= ~16%) even when the user
                    // sets low cabin brightness (e.g. 40%), preventing individual strip LEDs from shifting color.
                    val diodeSafeDistantFloor = (16f / maxBrightness.coerceAtLeast(16f)).coerceIn(0.16f, 0.45f)
                    val velvet = AlbumPaletteExtractor.blendWithVelvetFade(
                        startArgb = fromFrame.pureColorArgb,
                        endArgb = toFrame.pureColorArgb,
                        fraction = easedT,
                        closeMinBrightness = 0.50f,
                        distantMinBrightness = diodeSafeDistantFloor,
                    )
                    velvet.pureColorArgb to velvet.brightnessFactor
                }

                val baseBrightness = when (saved.coverSyncStyle) {
                    CoverSyncStyle.LATIDO -> {
                        val envelope = computePulseEnvelope(
                            phase = effectivePhase,
                            waveform = saved.pulseWaveform,
                            musicSynced = isMusicBeatSynced,
                        )
                        val normalizedLevel = (minFloor + (1f - minFloor) * envelope).coerceIn(0f, 1f)
                        val perceptual = normalizedLevel.pow(1.25f)
                        val rawBright = maxBrightness * perceptual
                        if (isZeroFloor) {
                            rawBright.coerceIn(0f, 100f)
                        } else {
                            rawBright.coerceIn(10f.coerceAtMost(maxBrightness), 100f)
                        }
                    }

                    CoverSyncStyle.FLUJO_SUAVE -> {
                        (maxBrightness * toFrame.transitionFadeFactor).coerceIn(10f.coerceAtMost(maxBrightness), 100f)
                    }

                    CoverSyncStyle.FIJO -> maxBrightness
                }

                // Single unified fade factor during song/color changes (avoids double-dimming by
                // taking the smoother minimum envelope instead of multiplying two deep dips together).
                val outBrightness = if (songFadeFactor < 1f) {
                    val fadedTarget = (maxBrightness * songFadeFactor).coerceIn(10f.coerceAtMost(maxBrightness), 100f)
                    minOf(baseBrightness, fadedTarget)
                } else {
                    baseBrightness
                }

                val minBrInt = if (saved.coverSyncStyle == CoverSyncStyle.LATIDO && isZeroFloor) 0 else 10
                val outBrightnessInt = outBrightness.roundToInt().coerceIn(minBrInt.coerceAtMost(saved.brightness), 100)
                val uiBrightness = outBrightnessInt.coerceAtLeast(8)
                val currentPb = _playback.value
                if (colorDelta(currentPb.liveLedArgb, outPrimary) >= 2 ||
                    currentPb.liveBrightnessPercent != uiBrightness
                ) {
                    _playback.update {
                        it.copy(
                            liveLedArgb = outPrimary,
                            liveBrightnessPercent = uiBrightness,
                        )
                    }
                }

                val connectedNow = bleState.value.connectedCount
                val minDelta = if (saved.ultraStableLongStrips) 3 else 2
                val minBrightDelta = if (saved.ultraStableLongStrips) 1.5f else 1.0f
                val shouldDispatch = connectedNow > 0 && (
                    !hasSentInitial ||
                        connectedNow != lastConnectedCount ||
                        colorDelta(outPrimary, lastSentPrimary) >= minDelta ||
                        abs(outBrightness - lastSentBrightness) >= minBrightDelta
                    )

                if (shouldDispatch) {
                    hasSentInitial = true
                    lastConnectedCount = connectedNow
                    lastSentPrimary = outPrimary
                    lastSentBrightness = outBrightness
                    bleManager.sendLiveColors(
                        primaryArgb = outPrimary,
                        secondaryArgb = outPrimary,
                        dualZoneSplit = false,
                        brightnessPercent = outBrightnessInt,
                        defaultColorOrder = saved.colorOrder,
                        pureLedCalibration = saved.pureLedCalibration,
                        stripBalancePercent = saved.stripBalancePercent,
                    )
                } else if (connectedNow == 0) {
                    lastConnectedCount = 0
                }

                // Sync clean song color (never dimmed by beat/cabin brightness) to TS10 radio buttons.
                // In Fijo/Latido send the exact destination hue so buttons jump cleanly once without muddy intermediates.
                if (saved.powerOn && saved.syncRadioButtonColor) {
                    val radioColor = if (saved.coverSyncStyle == CoverSyncStyle.FLUJO_SUAVE) {
                        outPrimary
                    } else {
                        toFrame.pureColorArgb
                    }
                    Ts10PanelLedController.applyColorAsync(scope, radioColor, force = false, note = "SYNC")
                }

                val dtSec = dtMs / 1000f
                val playPace = if (isPlaying) 1.0f else 0.72f
                val speedNorm = (saved.transitionSpeed / 100f).coerceIn(0.05f, 1f)
                val cyclesPerSec = when (saved.coverSyncStyle) {
                    CoverSyncStyle.LATIDO -> 0.08f + speedNorm.pow(1.55f) * 0.54f
                    CoverSyncStyle.FLUJO_SUAVE -> {
                        val baseHz = 0.012f + speedNorm.pow(1.75f) * 0.140f
                        if (saved.flowThreeColors) baseHz * 0.80f else baseHz
                    }
                    CoverSyncStyle.FIJO -> 0.04f
                }
                if (!isMusicBeatSynced && !isIdleFijo) {
                    phase = (phase + cyclesPerSec * dtSec * playPace) % 1f
                }
                delay(stepMs)
            }
        }
    }

    /**
     * Smooth mathematical pulse curves with zero discontinuities.
     * When musicSynced = true, peaks align cleanly onto beat start (p ≈ 0.0) with wide
     * BLE-friendly lobes so ~6-8 Hz frames render every rise and fall without aliasing or flashing.
     */
    fun computePulseEnvelope(
        phase: Float,
        waveform: PulseWaveform,
        musicSynced: Boolean = false,
    ): Float {
        val p = ((phase % 1f) + 1f) % 1f
        return when (waveform) {
            PulseWaveform.SMOOTH_WAVE -> {
                if (musicSynced) {
                    // Cosine locked to p = 0.0 downbeat peak and p = 0.5 smooth trough
                    ((1.0 + cos(p * 2.0 * PI)) * 0.5).toFloat().coerceIn(0f, 1f)
                } else {
                    ((1.0 - cos(p * 2.0 * PI)) * 0.5).toFloat().coerceIn(0f, 1f)
                }
            }

            PulseWaveform.DOUBLE_HEARTBEAT -> {
                val p1 = if (musicSynced) 0.06f else 0.18f
                val p2 = if (musicSynced) 0.42f else 0.46f
                val w1 = if (musicSynced) 0.175f else 0.16f
                val w2 = if (musicSynced) 0.185f else 0.17f
                val d1 = ((p - p1) / w1).toDouble()
                val d2 = ((p - p2) / w2).toDouble()
                val lub = exp(-d1 * d1)
                val dub = 0.78 * exp(-d2 * d2)
                maxOf(lub, dub).toFloat().coerceIn(0f, 1f)
            }

            PulseWaveform.DEEP_BREATH -> {
                if (musicSynced) {
                    when {
                        p < 0.18f -> 1f
                        else -> {
                            val u = (p - 0.18f) / 0.82f
                            ((1.0 + cos(u * PI)) * 0.5).toFloat().pow(1.25f)
                        }
                    }.coerceIn(0f, 1f)
                } else {
                    when {
                        p < 0.38f -> {
                            val u = p / 0.38f
                            ((1.0 - cos(u * PI)) * 0.5).toFloat()
                        }
                        p < 0.52f -> 1f
                        else -> {
                            val u = (p - 0.52f) / 0.48f
                            ((1.0 + cos(u * PI)) * 0.5).toFloat()
                        }
                    }.coerceIn(0f, 1f)
                }
            }
        }
    }

    private fun shiftHueNeon(argb: Int, deltaDeg: Float): Int {
        val hsv = FloatArray(3)
        AlbumPaletteExtractor.rgbToHsv((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF, hsv)
        return AlbumPaletteExtractor.nearestNeonAnchor(hsv[0] + deltaDeg)
    }

    private fun colorDelta(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
        val dg = abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
        val db = abs((a and 0xFF) - (b and 0xFF))
        return dr + dg + db
    }

    private fun hex6(argb: Int): String = String.format("#%06X", 0xFFFFFF and argb)

    fun setActivityVisible(visible: Boolean) {
        isActivityVisible = visible
        visibilityConfirmJob?.cancel()
        visibilityConfirmJob = null
        if (visible) {
            visibilityConfirmJob = scope.launch {
                delay(1600L)
                if (isActivityVisible) {
                    autoOpenHandledForCurrentWake = true
                    retryLaunchJob?.cancel()
                    retryLaunchJob = null
                }
            }
        }
    }

    private fun recordSleepWallClock() {
        wakePrefs.edit().putLong("last_sleep_wall_ms", System.currentTimeMillis()).apply()
    }

    private fun recordLaunchWallClock() {
        wakePrefs.edit().putLong("last_launch_wall_ms", System.currentTimeMillis()).apply()
    }

    fun recordServiceAliveHeartbeat() {
        wakePrefs.edit().putLong("last_alive_wall_ms", System.currentTimeMillis()).apply()
    }

    private fun wasAppDownLongEnoughForCarWake(nowWall: Long, thresholdMs: Long = 5_000L): Boolean {
        val lastAliveWall = wakePrefs.getLong("last_alive_wall_ms", 0L)
        return lastAliveWall > 0L && (nowWall - lastAliveWall) >= thresholdMs
    }

    fun checkColdBootAutoStart() {
        val uptimeMs = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val downtimeWake = wasAppDownLongEnoughForCarWake(nowWall, thresholdMs = 5_000L)
        if (uptimeMs >= 180_000L && !downtimeWake) return
        scope.launch {
            delay(1100L)
            if (isActivityVisible || autoOpenHandledForCurrentWake) return@launch
            val saved = applyLockOverrides(prefsStore.getSnapshot())
            if (!saved.autoOpenOnCarStart) return@launch
            val checkWall = System.currentTimeMillis()
            val lastLaunchWall = wakePrefs.getLong("last_launch_wall_ms", 0L)
            if (lastLaunchWall > 0L && (checkWall - lastLaunchWall) < 20_000L) return@launch
            bootAutoMinimizeConsumed = false
            DiagnosticLogger.log(
                "BOOT",
                "Arranque coche detectado en App.onCreate (uptime=${uptimeMs}ms downtimeWake=$downtimeWake)",
            )
            onCarStartedEvent(triggerOpenUi = true, reason = "cold_boot_process")
        }
    }

    fun isSavedBleControllerAddress(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return _prefs.value.savedBleDevices.any { it.address.equals(address, ignoreCase = true) }
    }

    fun onNotificationListenerConnected() {
        val nowWall = System.currentTimeMillis()
        val downtimeWake = wasAppDownLongEnoughForCarWake(nowWall, thresholdMs = 5_000L)
        recordServiceAliveHeartbeat()
        val saved = _prefs.value
        syncForegroundServiceState(
            savedOverride = saved,
            forceKeepAliveForAutoConnect = saved.autoConnectBle && saved.savedBleDevices.isNotEmpty(),
        )
        if (!isActivityVisible &&
            !autoOpenHandledForCurrentWake &&
            saved.autoOpenOnCarStart &&
            (SystemClock.elapsedRealtime() < 180_000L || downtimeWake)
        ) {
            val lastLaunchWall = wakePrefs.getLong("last_launch_wall_ms", 0L)
            if (lastLaunchWall == 0L || (nowWall - lastLaunchWall) >= 20_000L) {
                bootAutoMinimizeConsumed = false
                DiagnosticLogger.log("BOOT", "SysBind NotificationListener -> auto-inicio (down=$downtimeWake)")
                onCarStartedEvent(triggerOpenUi = true, reason = "notification_listener_bind")
            }
        }
    }

    fun shouldTreatColdBootLaunchAsAutoStart(intentHasCarAutoStart: Boolean): Boolean {
        if (intentHasCarAutoStart) return true
        val saved = _prefs.value
        if (!saved.autoOpenOnCarStart || !saved.autoMinimizeAfterCarConnect) return false
        if (bootAutoMinimizeConsumed) return false
        // Only treat untagged LAUNCHER launches as TS10 cold auto-start right after boot (< 95s);
        // manual icon taps afterwards always stay open for the user.
        return SystemClock.elapsedRealtime() < 95_000L
    }

    fun consumeBootAutoMinimize() {
        bootAutoMinimizeConsumed = true
    }

    fun markCarEnteredSleep() {
        lastScreenOffElapsedMs = SystemClock.elapsedRealtime()
        recordSleepWallClock()
        autoOpenHandledForCurrentWake = false
        lastAutoLaunchElapsedMs = 0L
        bootAutoMinimizeConsumed = false
        retryLaunchJob?.cancel()
        retryLaunchJob = null
        DiagnosticLogger.log("BOOT", "Reposo coche detectado -> auto-inicio rearmado")
    }

    fun onCarWakeFromServiceMonitor(reason: String) {
        if (isActivityVisible) return
        autoOpenHandledForCurrentWake = false
        lastAutoLaunchElapsedMs = 0L
        lastScreenOffElapsedMs = 0L
        bootAutoMinimizeConsumed = false
        wakePrefs.edit().remove("last_sleep_wall_ms").apply()
        DiagnosticLogger.log("BOOT", "Monitor TS10 despertó -> $reason")
        onCarStartedEvent(triggerOpenUi = true, reason = reason)
    }

    fun onScreenOff() {
        lastScreenOffElapsedMs = SystemClock.elapsedRealtime()
        recordSleepWallClock()
    }

    fun onCarAccOff() {
        DiagnosticLogger.log("BOOT", "ACC_OFF detectado -> preparando próximo arranque")
        markCarEnteredSleep()
    }

    fun onBluetoothAdapterStateChanged(btState: Int) {
        when (btState) {
            BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                wasBluetoothOff = true
                markCarEnteredSleep()
                bleManager.handleBluetoothAdapterStateChanged(false)
            }

            BluetoothAdapter.STATE_ON -> {
                val nowElapsed = SystemClock.elapsedRealtime()
                if (!wasBluetoothOff &&
                    lastBtOnHandledElapsedMs > 0L &&
                    (nowElapsed - lastBtOnHandledElapsedMs) < 350L
                ) {
                    return
                }
                lastBtOnHandledElapsedMs = nowElapsed
                bleManager.handleBluetoothAdapterStateChanged(true)
                val nowWall = System.currentTimeMillis()
                val lastSleepWall = wakePrefs.getLong("last_sleep_wall_ms", 0L)
                val lastLaunchWall = wakePrefs.getLong("last_launch_wall_ms", 0L)
                val sleptWall = lastSleepWall > 0L && (nowWall - lastSleepWall) >= 5_000L
                val downtimeWake = wasAppDownLongEnoughForCarWake(nowWall, thresholdMs = 5_000L)
                val freshBoot = nowElapsed < 180_000L &&
                    (lastLaunchWall == 0L || (nowWall - lastLaunchWall) >= 15_000L)
                val wokeFromBtSleep = CarWakePolicy.shouldOpenForBluetoothOn(
                    wasBluetoothOff = wasBluetoothOff,
                    sleptWall = sleptWall,
                    downtimeWake = downtimeWake,
                    freshBoot = freshBoot,
                    isActivityVisible = isActivityVisible,
                    autoOpenHandledForCurrentWake = autoOpenHandledForCurrentWake,
                )
                if (wokeFromBtSleep) {
                    bootAutoMinimizeConsumed = false
                    lastScreenOffElapsedMs = 0L
                    wakePrefs.edit().remove("last_sleep_wall_ms").apply()
                }
                wasBluetoothOff = false
                DiagnosticLogger.log(
                    "BOOT",
                    "BT_ON: open=$wokeFromBtSleep sleptWall=$sleptWall down=$downtimeWake boot=$freshBoot vis=$isActivityVisible",
                )
                onCarStartedEvent(
                    triggerOpenUi = wokeFromBtSleep,
                    reason = "bluetooth_on",
                )
            }
        }
    }

    fun onScreenOrUserWake(
        reason: String = "screen_on",
        sourceDeviceAddress: String? = null,
        requireExplicitSleep: Boolean = false,
        onComplete: (() -> Unit)? = null,
    ) {
        if (isSavedBleControllerAddress(sourceDeviceAddress)) {
            onComplete?.invoke()
            return
        }
        val elapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val lastSleepWall = wakePrefs.getLong("last_sleep_wall_ms", 0L)
        val lastLaunchWall = wakePrefs.getLong("last_launch_wall_ms", 0L)

        val sleptElapsed = lastScreenOffElapsedMs > 0L && (elapsed - lastScreenOffElapsedMs) >= 5_000L
        val sleptWall = lastSleepWall > 0L && (nowWall - lastSleepWall) >= 5_000L
        val downtimeWake = wasAppDownLongEnoughForCarWake(nowWall, thresholdMs = 5_000L)
        val freshBoot = elapsed < 180_000L &&
            (lastLaunchWall == 0L || (nowWall - lastLaunchWall) >= 15_000L)

        val wakeDetected = !requireExplicitSleep &&
            CarWakePolicy.hasGenuineWakeEvidence(
                wasBluetoothOff = wasBluetoothOff,
                sleptElapsed = sleptElapsed,
                sleptWall = sleptWall,
                downtimeWake = downtimeWake,
                freshBoot = freshBoot,
            )
        if (wakeDetected) {
            lastScreenOffElapsedMs = 0L
            wakePrefs.edit().remove("last_sleep_wall_ms").apply()
            autoOpenHandledForCurrentWake = false
            bootAutoMinimizeConsumed = false
        }
        val shouldOpen = CarWakePolicy.shouldOpenForScreenOrDeviceWake(
            wasBluetoothOff = wasBluetoothOff,
            sleptElapsed = sleptElapsed,
            sleptWall = sleptWall,
            downtimeWake = downtimeWake,
            freshBoot = freshBoot,
            isSavedBleDevice = false,
            isActivityVisible = isActivityVisible,
            autoOpenHandledForCurrentWake = autoOpenHandledForCurrentWake,
        )
        DiagnosticLogger.log(
            "BOOT",
            "Wake($reason): open=$shouldOpen sElap=$sleptElapsed sWall=$sleptWall down=$downtimeWake boot=$freshBoot vis=$isActivityVisible",
        )
        onCarStartedEvent(
            triggerOpenUi = shouldOpen,
            reason = reason,
            onComplete = onComplete,
        )
    }

    /**
     * Fires MainActivity synchronously inside BroadcastReceiver.onReceive() while the system's
     * temporary Background Activity Launch (BAL) exemption is active (before coroutines/delays).
     */
    fun launchFromBroadcastSynchronously(
        reason: String,
        sourceDeviceAddress: String? = null,
    ) {
        val saved = _prefs.value
        if (!saved.autoOpenOnCarStart) return
        if (isSavedBleControllerAddress(sourceDeviceAddress)) return

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val isExplicitBootOrAcc = CarWakePolicy.isExplicitCarStartAction(reason)

        if (isExplicitBootOrAcc) {
            if (!isActivityVisible) {
                autoOpenHandledForCurrentWake = false
                bootAutoMinimizeConsumed = false
            }
        } else {
            val lastSleepWall = wakePrefs.getLong("last_sleep_wall_ms", 0L)
            val lastLaunchWall = wakePrefs.getLong("last_launch_wall_ms", 0L)
            val sleptElapsed = lastScreenOffElapsedMs > 0L && (nowElapsed - lastScreenOffElapsedMs) >= 5_000L
            val sleptWall = lastSleepWall > 0L && (nowWall - lastSleepWall) >= 5_000L
            val downtimeWake = wasAppDownLongEnoughForCarWake(nowWall, thresholdMs = 5_000L)
            val freshBoot = nowElapsed < 180_000L &&
                (lastLaunchWall == 0L || (nowWall - lastLaunchWall) >= 15_000L)
            val wakeDetected = CarWakePolicy.hasGenuineWakeEvidence(
                wasBluetoothOff = wasBluetoothOff,
                sleptElapsed = sleptElapsed,
                sleptWall = sleptWall,
                downtimeWake = downtimeWake,
                freshBoot = freshBoot,
            )
            if (!wakeDetected) return
            if (!isActivityVisible) {
                autoOpenHandledForCurrentWake = false
                bootAutoMinimizeConsumed = false
            }
        }

        if (isActivityVisible || autoOpenHandledForCurrentWake) return
        if (nowElapsed - lastAutoLaunchElapsedMs < 6_000L) return

        DiagnosticLogger.log("BOOT", "Lanzamiento síncrono en broadcast ($reason)")
        launchMainActivityForCarStart(
            retryIfCovered = true,
            bypassVisibleCheck = false,
            extendedColdBootRetry = isExplicitBootOrAcc || nowElapsed < 180_000L,
        )
    }

    fun onCarStartedEvent(
        triggerOpenUi: Boolean,
        reason: String,
        onComplete: (() -> Unit)? = null,
    ) {
        scope.launch {
            try {
                val isBootOrAccAction = reason.contains("BOOT", ignoreCase = true) ||
                    reason.contains("ACC", ignoreCase = true) ||
                    reason.contains("POWERON", ignoreCase = true) ||
                    reason.contains("POWER_ON", ignoreCase = true) ||
                    reason.contains("WAKEUP", ignoreCase = true) ||
                    reason.contains("USER_PRESENT", ignoreCase = true) ||
                    reason.contains("suspend_resume", ignoreCase = true) ||
                    reason.contains("screen_interactive", ignoreCase = true) ||
                    reason.contains("cold_boot", ignoreCase = true)
                if (isBootOrAccAction && !isActivityVisible) {
                    autoOpenHandledForCurrentWake = false
                    bootAutoMinimizeConsumed = false
                }

                val saved = applyLockOverrides(prefsStore.getSnapshot())
                _prefs.value = saved
                bleManager.setSelectedProfile(ProtocolProfile.fromId(saved.protocolId))
                bleManager.setDeviceOverrides(saved.deviceProfiles, saved.deviceColorOrders)
                bleManager.setChannelColorOrderOverrides(saved.strip7bColorOrder, saved.footwell7eColorOrder)
                bleManager.setUltraStableLongStrips(saved.ultraStableLongStrips)
                bleManager.refreshAdapterState()

                DiagnosticLogger.log(
                    "BOOT",
                    "CarStart reason=$reason open=$triggerOpenUi autoOpen=${saved.autoOpenOnCarStart} bt=${bleState.value.isBluetoothEnabled}",
                )

                syncForegroundServiceState(
                    savedOverride = saved,
                    forceKeepAliveForAutoConnect = saved.autoConnectBle && saved.savedBleDevices.isNotEmpty(),
                )

                if (saved.autoEnableBluetooth && !bleState.value.isBluetoothEnabled) {
                    bleManager.tryAutoEnableBluetooth()
                    delay(800L)
                    bleManager.refreshAdapterState()
                }

                if (_playback.value.track == null) {
                    val restoredArgb = if (saved.syncEnabled) saved.lastLiveLedArgb else saved.manualColorArgb
                    _playback.update { it.copy(liveLedArgb = restoredArgb) }
                }

                if (triggerOpenUi && saved.autoOpenOnCarStart && !autoOpenHandledForCurrentWake) {
                    launchMainActivityForCarStart(
                        retryIfCovered = true,
                        extendedColdBootRetry = isBootOrAccAction || SystemClock.elapsedRealtime() < 180_000L,
                    )
                }

                if (saved.autoConnectBle &&
                    saved.savedBleDevices.isNotEmpty() &&
                    bleManager.hasBleConnectPermission()
                ) {
                    autoConnectAttempted = true
                    connectAllSavedDevicesStaggered(saved)
                    scheduleAutoReconnectIfNeeded(aggressiveCarStart = true)
                }

                ensureLoopsState(saved)
            } finally {
                onComplete?.invoke()
            }
        }
    }

    fun simulateCarStartLaunchTest() {
        DiagnosticLogger.log("BOOT", "Prueba manual de auto-inicio TS10 disparada")
        autoOpenHandledForCurrentWake = false
        lastAutoLaunchElapsedMs = 0L
        bootAutoMinimizeConsumed = false
        scope.launch {
            delay(400L)
            launchMainActivityForCarStart(retryIfCovered = false, bypassVisibleCheck = true)
        }
    }

    private fun launchMainActivityForCarStart(
        retryIfCovered: Boolean = false,
        bypassVisibleCheck: Boolean = false,
        extendedColdBootRetry: Boolean = false,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (!bypassVisibleCheck && (isActivityVisible || autoOpenHandledForCurrentWake)) return
        if (!bypassVisibleCheck && now - lastAutoLaunchElapsedMs < 6_000L) return
        lastAutoLaunchElapsedMs = now
        // autoOpenHandledForCurrentWake locks only after 1.6s of continuous MainActivity visibility
        // so TS10 boot logos or factory launchers cannot suppress launch retries.
        recordLaunchWallClock()

        val launchIntent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            putExtra("car_auto_start", true)
        }

        fun fireLaunchAttempt(attemptTag: String) {
            val canDrawOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appContext)
            var startedDirect = false
            if (canDrawOverlay) {
                startedDirect = runCatching {
                    appContext.startActivity(launchIntent)
                    true
                }.getOrElse { err ->
                    DiagnosticLogger.log("BOOT", "$attemptTag startActivity(overlay) err: ${err.message}")
                    false
                }
            }
            if (!startedDirect) {
                val pendingOk = runCatching {
                    val pending = PendingIntent.getActivity(
                        appContext,
                        9101,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val opts = ActivityOptions.makeBasic()
                            .setPendingIntentCreatorBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                        pending.send(appContext, 0, null, null, null, null, opts.toBundle())
                    } else {
                        pending.send()
                    }
                    true
                }.getOrDefault(false)
                if (!pendingOk) {
                    runCatching { appContext.startActivity(launchIntent) }.onFailure { err ->
                        DiagnosticLogger.log("BOOT", "$attemptTag fallback err: ${err.message}", isError = true)
                    }
                } else {
                    DiagnosticLogger.log("BOOT", "$attemptTag PendingIntent BAL enviado")
                }
            } else {
                DiagnosticLogger.log("BOOT", "$attemptTag MainActivity lanzada (overlay=$canDrawOverlay)")
            }
        }

        fireLaunchAttempt("Try#0")

        if (retryIfCovered) {
            retryLaunchJob?.cancel()
            retryLaunchJob = scope.launch {
                val delays = if (extendedColdBootRetry) {
                    listOf(1800L, 2500L, 3500L, 4500L)
                } else {
                    listOf(1600L, 2200L, 3000L)
                }
                for ((idx, waitMs) in delays.withIndex()) {
                    delay(waitMs)
                    if (isActivityVisible && autoOpenHandledForCurrentWake) break
                    val saved = _prefs.value
                    if (!saved.autoOpenOnCarStart) break
                    if (!isActivityVisible) {
                        fireLaunchAttempt("Retry#${idx + 1}")
                    }
                }
            }
        }
    }

    fun reconnectSavedDevicesIfNeeded() {
        val saved = _prefs.value
        bleManager.refreshAdapterState()
        if (!saved.autoConnectBle ||
            saved.savedBleDevices.isEmpty() ||
            !bleManager.hasBleConnectPermission() ||
            !bleState.value.isBluetoothEnabled
        ) {
            return
        }
        val currentBle = bleState.value
        val hasDisconnected = saved.savedBleDevices.any { dev ->
            !bleManager.isManuallyDisconnected(dev.address) &&
                currentBle.devicesByAddress[dev.address] == null
        }
        if (hasDisconnected) {
            connectAllSavedDevicesStaggered(saved)
            scheduleAutoReconnectIfNeeded(aggressiveCarStart = true)
        }
    }

    fun ensureBackgroundServiceFromForeground() {
        syncForegroundServiceState()
    }

    private fun syncForegroundServiceState(
        savedOverride: SavedAppPrefs? = null,
        forceKeepAliveForAutoConnect: Boolean = false,
    ) {
        val saved = savedOverride ?: _prefs.value
        val hasSavedAutoConnect = saved.autoConnectBle && saved.savedBleDevices.isNotEmpty()
        val shouldRunService = (saved.powerOn &&
            (saved.syncEnabled || bleState.value.isConnected || hasSavedAutoConnect) &&
            (saved.isSpotifyLoggedIn || bleState.value.isConnected || hasSavedAutoConnect)) ||
            forceKeepAliveForAutoConnect

        if (shouldRunService) {
            SymphonySyncService.requestStart(appContext)
        } else {
            SymphonySyncService.requestStop(appContext)
        }
    }

    fun buildDiagnosticReport(): String {
        val saved = _prefs.value
        val ble = bleState.value
        val pb = _playback.value
        val hasOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appContext)
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isNoBattery = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            pm?.isIgnoringBatteryOptimizations(appContext.packageName) == true
        val hasSysBind = NotificationManagerCompat.getEnabledListenerPackages(appContext)
            .contains(appContext.packageName)

        val devsSummary = ble.devicesByAddress.values.joinToString(" ; ") { d ->
            val eff = bleManager.effectiveProfileForAddress(d.address, d.detectedProfile).id
            val ord = saved.deviceColorOrders[d.address]?.id ?: "Global(${saved.colorOrder.id})"
            "${d.name}(${d.address}) st=${d.status} uuid=${d.activeCharUuid?.take(8) ?: "-"} prof=$eff ord=$ord tx=${d.lastTxHex ?: "-"}"
        }.ifBlank { "Ninguno conectado (guardados=${saved.savedBleDevices.size})" }

        val palStr = "P=${hex6(pb.palette.primaryArgb)} S=${hex6(pb.palette.secondaryArgb)} A=${hex6(pb.palette.accentArgb)} slot=${pb.activePaletteSlot}"
        val bpmStr = pb.detectedBpm?.let { "${it.roundToInt()}BPM(${pb.beatSourceLabel ?: "-"})" } ?: "sin-BPM"
        val radioLedSummary = Ts10PanelLedController.diagnosticSummary(saved.syncRadioButtonColor)
        val header = listOf(
            "TS10 Permisos: BT_ON=${ble.isBluetoothEnabled} Overlay=$hasOverlay SinAhorro=$isNoBattery SysBind=$hasSysBind AutoOpen=${saved.autoOpenOnCarStart} AutoMin=${saved.autoMinimizeAfterCarConnect} RadioLED=$radioLedSummary",
            "Estado LED: power=${saved.powerOn} sync=${saved.syncEnabled} modo=${saved.coverSyncStyle.id} onda=${saved.pulseWaveform.id} beatSync=${saved.syncBeatToMusic}(half=${saved.beatHalfTime}) $bpmStr",
            "Ajustes: brillo=${saved.brightness}% minPulso=${saved.pulseMinBrightness}% vel=${saved.transitionSpeed} suavColor=${saved.colorSmoothingSpeed} pureCal=${saved.pureLedCalibration} balTiras=${saved.stripBalancePercent}% ord7B=${saved.strip7bColorOrder?.id ?: "Auto"} ord7E=${saved.footwell7eColorOrder?.id ?: "Auto"} ultraEstable=${saved.ultraStableLongStrips}",
            "Color vivo: ${hex6(pb.liveLedArgb)} @ ${pb.liveBrightnessPercent}% | Paleta: $palStr",
            "Track: ${pb.track?.title ?: "Ninguno"} (${pb.track?.id ?: "-"})",
            "BLE Controladores: $devsSummary",
        )
        return DiagnosticLogger.buildFullReport(header)
    }

    fun clearDiagnosticLogs() {
        DiagnosticLogger.clear()
        DiagnosticLogger.log("SYNC", "Registro limpiado manualmente")
    }

    // --- User Controls ---

    fun togglePower(on: Boolean) {
        lockPrefs.edit().putBoolean("power_on", on).commit()
        _prefs.update { it.copy(powerOn = on) }
        val saved = _prefs.value
        ensureLoopsState(saved)
        scope.launch {
            prefsStore.setPowerOn(on)
            if (on) {
                restoreSavedConfigurationToControllers(saved)
            } else {
                lastSentHwBrightness = -1
                bleManager.sendPowerAll(false)
            }
        }
    }

    fun setBrightness(percent: Int) {
        val clamped = percent.coerceIn(10, 100)
        lockPrefs.edit().putInt("brightness", clamped).apply()
        _prefs.update { it.copy(brightness = clamped) }
        brightnessControlJob?.cancel()
        brightnessControlJob = scope.launch {
            prefsStore.setBrightness(clamped)
            delay(85L)
            val saved = _prefs.value
            val hwBrightness = 100
            if (saved.powerOn && hwBrightness != lastSentHwBrightness) {
                lastSentHwBrightness = hwBrightness
                bleManager.setKnownHwBrightness(hwBrightness)
                bleManager.sendControlPacketsAll { profile ->
                    LedProtocol.buildBrightnessPackets(profile, hwBrightness)
                }
                delay(75L)
            }
            if (saved.powerOn && saved.coverSyncStyle == CoverSyncStyle.FIJO) {
                val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                _playback.update { it.copy(liveLedArgb = color, liveBrightnessPercent = clamped) }
                sendColorWithPrefs(color, saved)
            }
        }
    }

    fun setSyncEnabled(enabled: Boolean) {
        lockPrefs.edit().putBoolean("sync_enabled", enabled).commit()
        _prefs.update { it.copy(syncEnabled = enabled) }
        scope.launch {
            prefsStore.setSyncEnabled(enabled)
            val saved = _prefs.value
            if (!saved.powerOn) return@launch
            if (animationJob?.isActive != true) {
                val chosen = if (enabled) {
                    _playback.value.palette.colorForSlot(_playback.value.activePaletteSlot)
                } else {
                    saved.manualColorArgb
                }
                _playback.update { it.copy(liveLedArgb = chosen) }
                sendColorWithPrefs(chosen, saved)
            }
        }
    }

    fun selectTrackColorSlot(slot: Int) {
        val clampedSlot = slot.coerceIn(0, 2)
        scope.launch {
            val pb = _playback.value
            val chosenArgb = pb.palette.colorForSlot(clampedSlot)
            val trackKey = trackStorageKey(pb.track)
            if (trackKey != null) {
                prefsStore.setTrackColorSlot(trackKey, clampedSlot)
                DiagnosticLogger.log("COLOR", "Guardado slot=$clampedSlot (${hex6(chosenArgb)}) para '${pb.track?.title}'")
            }
            lockPrefs.edit().putInt("last_live_led", chosenArgb).commit()
            _prefs.update { it.copy(lastLiveLedArgb = chosenArgb) }
            prefsStore.setLastLiveLedArgb(chosenArgb)

            val saved = _prefs.value
            if (!saved.syncEnabled) {
                if (saved.isSpotifyLoggedIn && pb.track != null) {
                    lockPrefs.edit().putBoolean("sync_enabled", true).commit()
                    _prefs.update { it.copy(syncEnabled = true) }
                    prefsStore.setSyncEnabled(true)
                } else {
                    lockPrefs.edit().putInt("manual_color", chosenArgb).commit()
                    _prefs.update { it.copy(manualColorArgb = chosenArgb) }
                    prefsStore.setManualColorArgb(chosenArgb)
                }
            }
            _playback.update { it.copy(activePaletteSlot = clampedSlot) }
            if (saved.powerOn && animationJob?.isActive != true) {
                _playback.update { it.copy(liveLedArgb = chosenArgb) }
                sendColorWithPrefs(chosenArgb, _prefs.value)
            }
        }
    }

    fun setCoverSyncStyle(style: CoverSyncStyle) {
        lockPrefs.edit().putString("cover_sync_style", style.id).commit()
        _prefs.update { it.copy(coverSyncStyle = style) }
        DiagnosticLogger.log("SYNC", "Modo fijado en ${style.id}")
        scope.launch {
            prefsStore.setCoverSyncStyle(style)
            val saved = _prefs.value
            if (saved.powerOn) {
                val hwBrightness = 100
                if (hwBrightness != lastSentHwBrightness) {
                    lastSentHwBrightness = hwBrightness
                    bleManager.setKnownHwBrightness(hwBrightness)
                    bleManager.sendControlPacketsAll { profile ->
                        LedProtocol.buildBrightnessPackets(profile, hwBrightness)
                    }
                    delay(75L)
                }
                if (style == CoverSyncStyle.FIJO) {
                    val color = if (saved.syncEnabled) {
                        _playback.value.palette.colorForSlot(_playback.value.activePaletteSlot)
                    } else {
                        saved.manualColorArgb
                    }
                    if (animationJob?.isActive != true) {
                        _playback.update {
                            it.copy(
                                liveLedArgb = color,
                                liveBrightnessPercent = saved.brightness,
                            )
                        }
                        sendColorWithPrefs(color, saved)
                    }
                }
            }
        }
    }

    fun setPulseWaveform(waveform: PulseWaveform) {
        lockPrefs.edit().putString("pulse_waveform", waveform.id).commit()
        _prefs.update { it.copy(pulseWaveform = waveform) }
        DiagnosticLogger.log("SYNC", "Curva de latido -> ${waveform.id}")
        scope.launch {
            prefsStore.setPulseWaveform(waveform)
        }
    }

    fun setSyncBeatToMusic(enabled: Boolean) {
        lockPrefs.edit().putBoolean("sync_beat_to_music", enabled).commit()
        _prefs.update { it.copy(syncBeatToMusic = enabled) }
        DiagnosticLogger.log("BEAT", "Sincronización BPM con canción -> $enabled")
        scope.launch {
            prefsStore.setSyncBeatToMusic(enabled)
        }
    }

    fun setBeatHalfTime(halfTime: Boolean) {
        lockPrefs.edit().putBoolean("beat_half_time", halfTime).commit()
        _prefs.update { it.copy(beatHalfTime = halfTime) }
        DiagnosticLogger.log("BEAT", "Cadencia latido musical -> ${if (halfTime) "1/2x suave" else "1x cada beat"}")
        scope.launch {
            prefsStore.setBeatHalfTime(halfTime)
        }
    }

    fun setFlowThreeColors(threeColors: Boolean) {
        lockPrefs.edit().putBoolean("flow_three_colors", threeColors).commit()
        _prefs.update { it.copy(flowThreeColors = threeColors) }
        scope.launch { prefsStore.setFlowThreeColors(threeColors) }
    }

    fun setFlowPulseDepth(depthPercent: Int) {
        val clamped = depthPercent.coerceIn(0, 65)
        lockPrefs.edit().putInt("flow_pulse_depth", clamped).apply()
        _prefs.update { it.copy(flowPulseDepth = clamped) }
        scope.launch { prefsStore.setFlowPulseDepth(clamped) }
    }

    fun setColorSmoothingSpeed(speed: Int) {
        val clamped = speed.coerceIn(5, 100)
        lockPrefs.edit().putInt("color_smoothing_speed", clamped).apply()
        _prefs.update { it.copy(colorSmoothingSpeed = clamped) }
        scope.launch { prefsStore.setColorSmoothingSpeed(clamped) }
    }

    fun setManualColor(argb: Int) {
        val wasOff = !_prefs.value.powerOn
        lockPrefs.edit()
            .putInt("manual_color", argb)
            .putBoolean("sync_enabled", false)
            .putBoolean("power_on", true)
            .commit()
        _prefs.update { it.copy(powerOn = true, manualColorArgb = argb, syncEnabled = false) }
        ensureLoopsState(_prefs.value)
        scope.launch {
            prefsStore.setManualColorArgb(argb)
            prefsStore.setManualEffectActive(false)
            prefsStore.setSyncEnabled(false)
            if (wasOff) {
                prefsStore.setPowerOn(true)
                bleManager.sendPowerAll(true)
                delay(360L)
            }
            val updatedSaved = _prefs.value
            if (updatedSaved.syncRadioButtonColor) {
                Ts10PanelLedController.applyColorAsync(scope, argb, force = true, note = "MANUAL")
            }
            if (animationJob?.isActive != true) {
                _playback.update { it.copy(liveLedArgb = argb, liveBrightnessPercent = updatedSaved.brightness) }
                sendColorWithPrefs(argb, updatedSaved)
            }
        }
    }

    fun connectBleDevice(address: String, name: String) {
        scope.launch {
            prefsStore.addSavedBleDevice(address, name)
            bleManager.connect(address, name)
        }
    }

    fun disconnectBleDevice(address: String) {
        scope.launch {
            prefsStore.removeSavedBleDevice(address)
            bleManager.disconnect(address)
        }
    }

    fun disconnectAllBleDevices() {
        bleManager.disconnectAll()
    }

    fun fullResetLightsAndControllers() {
        if (_playback.value.isResettingControllers || _playback.value.isRunningColorTest) return
        scope.launch {
            _playback.update { it.copy(isResettingControllers = true) }
            try {
                DiagnosticLogger.log("RESET", "Iniciando reseteo completo de luces y controladores")
                restoreConfigJob?.cancel()
                restoreConfigJob = null
                reconnectJob?.cancel()
                reconnectJob = null
                brightnessControlJob?.cancel()
                brightnessControlJob = null
                animationJob?.cancel()
                animationJob = null

                bleManager.stopScan()
                bleManager.clearControlQueue()

                val hadConnected = bleState.value.isConnected
                if (hadConnected) {
                    bleManager.setStatusMessage("Reseteando luces (1/4): apagando tiras y reposapiés…")
                    bleManager.sendPowerAll(false)
                    delay(1800L)

                    bleManager.setStatusMessage("Reseteando luces (2/4): encendiendo y fijando brillo 100%…")
                    bleManager.sendPowerAll(true)
                    delay(900L)

                    bleManager.setKnownHwBrightness(100)
                    bleManager.sendControlPacketsAll { profile ->
                        LedProtocol.buildBrightnessPackets(profile, 100)
                    }
                    delay(900L)

                    bleManager.setStatusMessage("Reseteando luces (3/4): enviando orden hardware RGB (7E 00 08 / 00 81)…")
                    bleManager.sendControlPacketsAll { profile ->
                        LedProtocol.buildHardwareColorOrderPackets(profile, ColorOrder.RGB)
                    }
                    delay(1050L)

                    val primaries = listOf(
                        "ROJO PURO" to 0xFFFF0000.toInt(),
                        "VERDE PURO" to 0xFF00FF00.toInt(),
                        "AZUL PURO" to 0xFF0000FF.toInt(),
                    )
                    for ((label, argb) in primaries) {
                        bleManager.setStatusMessage("Reseteando luces (4/4): comprobando $label…")
                        bleManager.sendLiveColorAll(
                            argb = argb,
                            brightnessPercent = 100,
                            colorOrder = ColorOrder.RGB,
                            pureLedCalibration = false,
                            stripBalancePercent = 0,
                        )
                        bleManager.forceRefreshLive()
                        delay(1600L)
                    }
                }

                // Clear all lighting/calibration lock overrides while keeping TS10 auto-start & radio LED toggles.
                lockPrefs.edit()
                    .remove("cover_sync_style")
                    .remove("pulse_waveform")
                    .remove("flow_three_colors")
                    .remove("flow_pulse_depth")
                    .remove("sync_beat_to_music")
                    .remove("beat_half_time")
                    .remove("transition_speed")
                    .remove("color_smoothing_speed")
                    .remove("pulse_min_brightness")
                    .remove("brightness")
                    .remove("sync_enabled")
                    .remove("power_on")
                    .remove("manual_color")
                    .remove("last_live_led")
                    .remove("pure_led_cal")
                    .remove("strip_balance_percent")
                    .remove("ultra_stable_long_strips")
                    .remove("color_order")
                    .remove("strip_7b_color_order")
                    .remove("footwell_7e_color_order")
                    .remove("protocol_id")
                    .commit()

                prefsStore.resetLightingAndControllersToDefaults()
                val freshSaved = applyLockOverrides(prefsStore.getSnapshot())
                _prefs.value = freshSaved
                lastSentHwBrightness = -1
                prevConnectedAddresses = emptySet()
                autoConnectAttempted = true

                bleManager.resetAndForgetAll()

                _playback.update {
                    it.copy(
                        activePaletteSlot = 0,
                        liveLedArgb = 0xFF00E1FF.toInt(),
                        liveBrightnessPercent = 100,
                        isResettingControllers = false,
                    )
                }

                if (freshSaved.syncRadioButtonColor) {
                    Ts10PanelLedController.applyColorAsync(
                        scope,
                        0xFF00E1FF.toInt(),
                        force = true,
                        note = "RESET",
                    )
                }

                ensureLoopsState(freshSaved)
                DiagnosticLogger.log("RESET", "Reseteo completo finalizado -> valores de fábrica RGB sin balance")

                if (bleState.value.isBluetoothEnabled && bleManager.hasBleScanPermission()) {
                    delay(250L)
                    bleManager.startScan()
                }
            } finally {
                _playback.update { it.copy(isResettingControllers = false) }
            }
        }
    }

    /**
     * Non-destructive live diagnostic: sends raw pure Red -> Green -> Blue -> White
     * with no calibration filters or balance so any strip with swapped channels (e.g. GRB)
     * stands out immediately without disconnecting or wiping saved devices.
     */
    fun runRgbPrimaryTest() {
        if (!bleState.value.isConnected ||
            _playback.value.isResettingControllers ||
            _playback.value.isRunningColorTest
        ) {
            return
        }
        scope.launch {
            _playback.update { it.copy(isRunningColorTest = true) }
            try {
                DiagnosticLogger.log("DIAG", "Iniciando test RGB puro (sin filtros ni balance)")
                animationJob?.cancel()
                animationJob = null
                val steps = listOf(
                    "ROJO PURO (FF 00 00)" to 0xFFFF0000.toInt(),
                    "VERDE PURO (00 FF 00)" to 0xFF00FF00.toInt(),
                    "AZUL PURO (00 00 FF)" to 0xFF0000FF.toInt(),
                    "BLANCO PURO (FF FF FF)" to 0xFFFFFFFF.toInt(),
                )
                for ((idx, entry) in steps.withIndex()) {
                    if (!bleState.value.isConnected) break
                    val (label, argb) = entry
                    bleManager.setStatusMessage("Test color ${idx + 1}/4: $label")
                    bleManager.sendLiveColorAll(
                        argb = argb,
                        brightnessPercent = 100,
                        colorOrder = ColorOrder.RGB,
                        pureLedCalibration = false,
                        stripBalancePercent = 0,
                    )
                    bleManager.forceRefreshLive()
                    delay(if (idx < 3) 2400L else 1400L)
                }
                bleManager.setStatusMessage(
                    "Test terminado. Si alguna tira salió verde en rojo, tiene el orden GRB en su caja (ajústalo en LED LAMP)."
                )
            } finally {
                _playback.update { it.copy(isRunningColorTest = false) }
                val saved = _prefs.value
                ensureLoopsState(saved)
                if (saved.powerOn && bleState.value.isConnected) {
                    val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                    sendColorWithPrefs(color, saved)
                }
            }
        }
    }

    /**
     * Sends the documented 7E hardware pin-order command (7E 00 08 [01..06] 00 00 00 00 EF)
     * to connected controllers, then shows raw pure Red (no filters or balance) so the user
     * can immediately confirm whether all strips now render pure Red identically.
     */
    fun applyHardwareColorOrder(order: ColorOrder) {
        if (!bleState.value.isConnected ||
            _playback.value.isResettingControllers ||
            _playback.value.isRunningColorTest
        ) {
            return
        }
        scope.launch {
            _playback.update { it.copy(isRunningColorTest = true) }
            try {
                animationJob?.cancel()
                animationJob = null
                val samplePkt = LedProtocol.buildHardwareColorOrderPacket(ProtocolProfile.ELK_LED_LAMP, order)
                val orderHex = samplePkt?.getOrNull(3)?.let { "%02X".format(it) } ?: "--"
                DiagnosticLogger.log("HW", "Enviando orden hardware ${order.label} (7E 00 08 $orderHex + 7E 00 81)")
                bleManager.setStatusMessage("Enviando orden hardware ${order.label} (7E 00 08 $orderHex + 00 81)…")
                bleManager.sendControlPacketsAll { profile ->
                    LedProtocol.buildHardwareColorOrderPackets(profile, order)
                }
                delay(750L)

                bleManager.setStatusMessage("Orden ${order.label} enviado -> comprobando ROJO PURO (FF 00 00)…")
                bleManager.sendLiveColorAll(
                    argb = 0xFFFF0000.toInt(),
                    brightnessPercent = 100,
                    colorOrder = ColorOrder.RGB,
                    pureLedCalibration = false,
                    stripBalancePercent = 0,
                )
                bleManager.forceRefreshLive()
                delay(3200L)
                bleManager.setStatusMessage(
                    "Orden HW ${order.label} aplicado. Si alguna tira no quedó en rojo, prueba otro chip HW o revisa la caja en LED LAMP."
                )
            } finally {
                _playback.update { it.copy(isRunningColorTest = false) }
                val saved = _prefs.value
                ensureLoopsState(saved)
                if (saved.powerOn && bleState.value.isConnected) {
                    val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                    sendColorWithPrefs(color, saved)
                }
            }
        }
    }

    fun setProtocolProfile(profile: ProtocolProfile) {
        lockPrefs.edit().putString("protocol_id", profile.id).commit()
        _prefs.update { it.copy(protocolId = profile.id) }
        bleManager.setSelectedProfile(profile)
        scope.launch {
            prefsStore.setProtocolId(profile.id)
        }
    }

    fun setColorOrder(order: ColorOrder) {
        lockPrefs.edit().putString("color_order", order.id).commit()
        _prefs.update { it.copy(colorOrder = order) }
        scope.launch {
            prefsStore.setColorOrder(order)
            val saved = _prefs.value
            if (saved.powerOn) {
                val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                sendColorWithPrefs(color, saved)
            }
        }
    }

    fun setStrip7bColorOrder(order: ColorOrder?) {
        lockPrefs.edit().putString("strip_7b_color_order", order?.id.orEmpty()).commit()
        _prefs.update { it.copy(strip7bColorOrder = order) }
        val savedNow = _prefs.value
        bleManager.setChannelColorOrderOverrides(order, savedNow.footwell7eColorOrder)
        DiagnosticLogger.log("COLOR", "Orden canal 7B (tiras) -> ${order?.id ?: "Auto"}")
        scope.launch {
            prefsStore.setStrip7bColorOrder(order)
            val saved = _prefs.value
            if (saved.powerOn && bleState.value.isConnected) {
                bleManager.sendLiveColorAll(
                    argb = 0xFFFF0000.toInt(),
                    brightnessPercent = 100,
                    colorOrder = saved.colorOrder,
                    pureLedCalibration = false,
                    stripBalancePercent = 0,
                )
                bleManager.forceRefreshLive()
            }
        }
    }

    fun setFootwell7eColorOrder(order: ColorOrder?) {
        lockPrefs.edit().putString("footwell_7e_color_order", order?.id.orEmpty()).commit()
        _prefs.update { it.copy(footwell7eColorOrder = order) }
        val savedNow = _prefs.value
        bleManager.setChannelColorOrderOverrides(savedNow.strip7bColorOrder, order)
        DiagnosticLogger.log("COLOR", "Orden canal 7E (puertas/pies) -> ${order?.id ?: "Auto"}")
        scope.launch {
            prefsStore.setFootwell7eColorOrder(order)
            val saved = _prefs.value
            if (saved.powerOn && bleState.value.isConnected) {
                bleManager.sendLiveColorAll(
                    argb = 0xFFFF0000.toInt(),
                    brightnessPercent = 100,
                    colorOrder = saved.colorOrder,
                    pureLedCalibration = false,
                    stripBalancePercent = 0,
                )
                bleManager.forceRefreshLive()
            }
        }
    }

    fun setPureLedCalibration(enabled: Boolean) {
        lockPrefs.edit().putBoolean("pure_led_cal", enabled).commit()
        _prefs.update { it.copy(pureLedCalibration = enabled) }
        scope.launch {
            prefsStore.setPureLedCalibration(enabled)
            val saved = _prefs.value
            if (saved.powerOn) {
                val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                sendColorWithPrefs(color, saved)
            }
        }
    }

    fun setStripBalancePercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        lockPrefs.edit().putInt("strip_balance_percent", clamped).apply()
        _prefs.update { it.copy(stripBalancePercent = clamped) }
        scope.launch {
            prefsStore.setStripBalancePercent(clamped)
            val saved = _prefs.value
            if (saved.powerOn) {
                val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                sendColorWithPrefs(color, saved)
            }
        }
    }

    fun setUltraStableLongStrips(enabled: Boolean) {
        lockPrefs.edit().putBoolean("ultra_stable_long_strips", enabled).commit()
        _prefs.update { it.copy(ultraStableLongStrips = enabled) }
        bleManager.setUltraStableLongStrips(enabled)
        scope.launch {
            prefsStore.setUltraStableLongStrips(enabled)
            DiagnosticLogger.log("BLE", "Modo Ultra-Estable Tiras Largas -> $enabled")
        }
    }

    fun setAutoConnectBle(enabled: Boolean) {
        lockPrefs.edit().putBoolean("auto_connect_ble", enabled).commit()
        _prefs.update { it.copy(autoConnectBle = enabled) }
        scope.launch {
            prefsStore.setAutoConnectBle(enabled)
            if (enabled) {
                reconnectSavedDevicesIfNeeded()
            }
        }
    }

    fun setAutoOpenOnCarStart(enabled: Boolean) {
        lockPrefs.edit().putBoolean("auto_open_on_car_start", enabled).commit()
        _prefs.update { it.copy(autoOpenOnCarStart = enabled) }
        scope.launch { prefsStore.setAutoOpenOnCarStart(enabled) }
    }

    fun setAutoMinimizeAfterCarConnect(enabled: Boolean) {
        lockPrefs.edit().putBoolean("auto_minimize_after_connect", enabled).commit()
        _prefs.update { it.copy(autoMinimizeAfterCarConnect = enabled) }
        scope.launch { prefsStore.setAutoMinimizeAfterCarConnect(enabled) }
    }

    fun setAutoEnableBluetooth(enabled: Boolean) {
        lockPrefs.edit().putBoolean("auto_enable_bt", enabled).commit()
        _prefs.update { it.copy(autoEnableBluetooth = enabled) }
        scope.launch {
            prefsStore.setAutoEnableBluetooth(enabled)
            if (enabled) {
                bleManager.tryAutoEnableBluetooth()
            }
        }
    }

    fun setSyncRadioButtonColor(enabled: Boolean) {
        lockPrefs.edit().putBoolean("sync_radio_button_color", enabled).commit()
        _prefs.update { it.copy(syncRadioButtonColor = enabled) }
        DiagnosticLogger.log("TS10-LED", "Sincronizar botones de la radio -> $enabled")
        scope.launch {
            prefsStore.setSyncRadioButtonColor(enabled)
            val saved = _prefs.value
            if (enabled && saved.powerOn) {
                val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                Ts10PanelLedController.applyColorAsync(scope, color, force = true, note = "TOGGLE")
            }
        }
    }

    fun setTransitionSpeed(speed: Int) {
        val clamped = speed.coerceIn(5, 100)
        lockPrefs.edit().putInt("transition_speed", clamped).apply()
        _prefs.update { it.copy(transitionSpeed = clamped) }
        scope.launch { prefsStore.setTransitionSpeed(clamped) }
    }

    fun setPulseMinBrightness(minPercent: Int) {
        val clamped = minPercent.coerceIn(0, 75)
        lockPrefs.edit().putInt("pulse_min_brightness", clamped).apply()
        _prefs.update { it.copy(pulseMinBrightness = clamped) }
        scope.launch { prefsStore.setPulseMinBrightness(clamped) }
    }

    fun setDeviceProtocol(address: String, profile: ProtocolProfile) {
        scope.launch {
            prefsStore.setDeviceProtocol(address, profile)
            val saved = _prefs.value
            val updatedMap = saved.deviceProfiles.toMutableMap().apply {
                if (profile == ProtocolProfile.AUTO) remove(address) else put(address, profile)
            }
            bleManager.setDeviceOverrides(updatedMap, saved.deviceColorOrders)
            if (saved.powerOn) {
                restoreSavedConfigurationToControllers(saved.copy(deviceProfiles = updatedMap))
            }
        }
    }

    fun setDeviceColorOrder(address: String, order: ColorOrder?) {
        scope.launch {
            prefsStore.setDeviceColorOrder(address, order)
            val saved = _prefs.value
            val updatedMap = saved.deviceColorOrders.toMutableMap().apply {
                if (order == null) remove(address) else put(address, order)
            }
            bleManager.setDeviceOverrides(saved.deviceProfiles, updatedMap)
            if (saved.powerOn) {
                val color = if (saved.syncEnabled) _playback.value.liveLedArgb else saved.manualColorArgb
                sendColorWithPrefs(color, saved.copy(deviceColorOrders = updatedMap))
            }
        }
    }

    fun testBleDevice(address: String) {
        scope.launch {
            val saved = _prefs.value
            bleManager.sendTestFlashToDevice(
                address = address,
                defaultColorOrder = saved.colorOrder,
                pureLedCalibration = saved.pureLedCalibration,
                stripBalancePercent = saved.stripBalancePercent,
            )
            delay(1200L)
            if (saved.powerOn) {
                restoreSavedConfigurationToControllers(saved)
            }
        }
    }

    fun setPollIntervalMs(intervalMs: Long) {
        scope.launch { prefsStore.setPollIntervalMs(intervalMs) }
    }

    fun saveCredentialsAndBuildAuthUrl(clientId: String, clientSecret: String): String? {
        val id = clientId.trim()
        val secret = clientSecret.trim()
        if (id.isBlank() || secret.isBlank()) {
            _playback.update { it.copy(authError = "Introduce Client ID y Client Secret válidos.") }
            return null
        }
        scope.launch { prefsStore.saveSpotifyCredentials(id, secret) }
        _playback.update { it.copy(authError = null, authFeedback = null) }
        return spotifyRepository.createAuthorizationUrl(id)
    }

    fun handleOAuthCallbackUri(uri: Uri) {
        val extracted = spotifyRepository.extractCodeFromCallback(uri)
        extracted.onFailure { err ->
            _playback.update { it.copy(authError = err.message, isAuthBusy = false) }
            return
        }
        val code = extracted.getOrNull() ?: return
        val saved = _prefs.value
        exchangeCode(saved.clientId, saved.clientSecret, code)
    }

    fun exchangeCode(clientId: String, clientSecret: String, codeOrUrl: String) {
        scope.launch {
            _playback.update { it.copy(isAuthBusy = true, authError = null, authFeedback = null) }
            val result = spotifyRepository.exchangeCodeAndSave(clientId, clientSecret, codeOrUrl)
            result.onSuccess { userName ->
                _playback.update {
                    it.copy(
                        isAuthBusy = false,
                        authFeedback = "Conectado y guardado como $userName",
                        authError = null,
                    )
                }
            }.onFailure { err ->
                _playback.update {
                    it.copy(
                        isAuthBusy = false,
                        authError = err.message ?: "No se pudo validar el código de Spotify",
                    )
                }
            }
        }
    }

    fun clearAuthMessages() {
        _playback.update { it.copy(authError = null, authFeedback = null) }
    }

    fun logoutSpotify(eraseCredentialsToo: Boolean) {
        scope.launch {
            beatLookupJob?.cancel()
            beatLookupJob = null
            lastTrackKey = null
            lastCoverUrl = null
            if (eraseCredentialsToo) {
                prefsStore.clearAllSpotifyAccount()
            } else {
                prefsStore.clearSpotifySession()
            }
            _playback.update {
                LivePlaybackState(authFeedback = "Sesión cerrada")
            }
        }
    }

    fun checkForUpdates(rawRepo: String) {
        val normalized = GitHubUpdateChecker.normalizeRepoInput(rawRepo)
        scope.launch {
            if (normalized.isNotBlank()) {
                prefsStore.saveGithubRepo(normalized)
            }
            _updateState.value = UpdateCheckState.Checking
            _updateState.value = GitHubUpdateChecker.checkLatestRelease(rawRepo)
        }
    }

    companion object {
        /**
         * Maps the user smoothing slider (5..100, higher = faster) to transition duration in ms.
         * Enforces a >= 3.0s floor so dual-controller BLE frames (~400ms cycle) always render a
         * calm fade-down -> swap -> fade-up instead of snapping in 2-3 frames.
         */
        fun computeTransitionDurationMs(colorSmoothingSpeed: Int): Float {
            val smoothNorm = ((100 - colorSmoothingSpeed.coerceIn(5, 100)) / 95f).coerceIn(0f, 1f)
            return 3000f + smoothNorm.pow(1.05f) * 5200f
        }
    }
}
