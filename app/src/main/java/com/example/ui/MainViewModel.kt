package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.SymphonyApp
import com.example.ble.BleUiState
import com.example.ble.ColorOrder
import com.example.ble.ProtocolProfile
import com.example.core.DiagnosticLogger
import com.example.core.DiagnosticStats
import com.example.core.LivePlaybackState
import com.example.data.CoverSyncStyle
import com.example.data.PulseWaveform
import com.example.data.SavedAppPrefs
import com.example.update.UpdateCheckState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

enum class AppTab(val label: String) {
    LIVE("En Vivo"),
    BLUETOOTH("Bluetooth"),
    ACCOUNT("Spotify"),
}

data class MainUiState(
    val prefs: SavedAppPrefs = SavedAppPrefs(),
    val ble: BleUiState = BleUiState(),
    val playback: LivePlaybackState = LivePlaybackState(),
    val updateState: UpdateCheckState = UpdateCheckState.Idle,
    val diagnosticStats: DiagnosticStats = DiagnosticStats(),
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = (application as SymphonyApp).syncEngine

    val uiState: StateFlow<MainUiState> = combine(
        engine.prefs,
        engine.bleState,
        engine.playback,
        engine.updateState,
        DiagnosticLogger.stats,
    ) { prefs, ble, playback, updateState, diagStats ->
        MainUiState(
            prefs = prefs,
            ble = ble,
            playback = playback,
            updateState = updateState,
            diagnosticStats = diagStats,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = MainUiState(),
    )

    fun hasBleScanPermission(): Boolean = engine.bleManager.hasBleScanPermission()
    fun hasBleConnectPermission(): Boolean = engine.bleManager.hasBleConnectPermission()
    fun refreshBluetoothState() = engine.bleManager.refreshAdapterState()
    fun startBleScan() = engine.bleManager.startScan()
    fun stopBleScan() = engine.bleManager.stopScan()

    fun connectBleDevice(address: String, name: String) = engine.connectBleDevice(address, name)
    fun disconnectBleDevice(address: String) = engine.disconnectBleDevice(address)
    fun disconnectAllBle() = engine.disconnectAllBleDevices()
    fun fullResetLightsAndControllers() = engine.fullResetLightsAndControllers()
    fun runRgbPrimaryTest() = engine.runRgbPrimaryTest()
    fun applyHardwareColorOrder(order: ColorOrder) = engine.applyHardwareColorOrder(order)
    fun testBleDevice(address: String) = engine.testBleDevice(address)
    fun setProtocolProfile(profile: ProtocolProfile) = engine.setProtocolProfile(profile)
    fun setDeviceProtocol(address: String, profile: ProtocolProfile) =
        engine.setDeviceProtocol(address, profile)
    fun setColorOrder(order: ColorOrder) = engine.setColorOrder(order)
    fun setDeviceColorOrder(address: String, order: ColorOrder?) =
        engine.setDeviceColorOrder(address, order)
    fun setStrip7bColorOrder(order: ColorOrder?) = engine.setStrip7bColorOrder(order)
    fun setFootwell7eColorOrder(order: ColorOrder?) = engine.setFootwell7eColorOrder(order)
    fun setPureLedCalibration(enabled: Boolean) = engine.setPureLedCalibration(enabled)
    fun setStripBalancePercent(percent: Int) = engine.setStripBalancePercent(percent)
    fun setUltraStableLongStrips(enabled: Boolean) = engine.setUltraStableLongStrips(enabled)
    fun setAutoConnectBle(enabled: Boolean) = engine.setAutoConnectBle(enabled)
    fun setAutoOpenOnCarStart(enabled: Boolean) = engine.setAutoOpenOnCarStart(enabled)
    fun setAutoMinimizeAfterCarConnect(enabled: Boolean) = engine.setAutoMinimizeAfterCarConnect(enabled)
    fun setAutoEnableBluetooth(enabled: Boolean) = engine.setAutoEnableBluetooth(enabled)
    fun setSyncRadioButtonColor(enabled: Boolean) = engine.setSyncRadioButtonColor(enabled)
    fun tryAutoEnableBluetooth(): Boolean = engine.bleManager.tryAutoEnableBluetooth()
    fun simulateCarStartLaunchTest() = engine.simulateCarStartLaunchTest()

    fun togglePower(on: Boolean) = engine.togglePower(on)
    fun setBrightness(percent: Int) = engine.setBrightness(percent)
    fun setTransitionSpeed(speed: Int) = engine.setTransitionSpeed(speed)
    fun setColorSmoothingSpeed(speed: Int) = engine.setColorSmoothingSpeed(speed)
    fun setPulseMinBrightness(minPercent: Int) = engine.setPulseMinBrightness(minPercent)
    fun setPulseWaveform(waveform: PulseWaveform) = engine.setPulseWaveform(waveform)
    fun setSyncBeatToMusic(enabled: Boolean) = engine.setSyncBeatToMusic(enabled)
    fun setBeatHalfTime(halfTime: Boolean) = engine.setBeatHalfTime(halfTime)
    fun shouldTreatColdBootLaunchAsAutoStart(intentHasCarAutoStart: Boolean): Boolean =
        engine.shouldTreatColdBootLaunchAsAutoStart(intentHasCarAutoStart)
    fun consumeBootAutoMinimize() = engine.consumeBootAutoMinimize()
    fun setFlowThreeColors(threeColors: Boolean) = engine.setFlowThreeColors(threeColors)
    fun setFlowPulseDepth(depthPercent: Int) = engine.setFlowPulseDepth(depthPercent)
    fun selectTrackColorSlot(slot: Int) = engine.selectTrackColorSlot(slot)
    fun setSyncEnabled(enabled: Boolean) = engine.setSyncEnabled(enabled)
    fun setCoverSyncStyle(style: CoverSyncStyle) = engine.setCoverSyncStyle(style)
    fun setManualColor(argb: Int) = engine.setManualColor(argb)
    fun setPollIntervalMs(intervalMs: Long) = engine.setPollIntervalMs(intervalMs)

    fun buildDiagnosticReport(): String = engine.buildDiagnosticReport()
    fun clearDiagnosticLogs() = engine.clearDiagnosticLogs()

    fun buildSpotifyAuthUrl(clientId: String, clientSecret: String): String? =
        engine.saveCredentialsAndBuildAuthUrl(clientId, clientSecret)

    fun handleOAuthCallback(uri: Uri) = engine.handleOAuthCallbackUri(uri)

    fun submitManualCallback(clientId: String, clientSecret: String, codeOrUrl: String) =
        engine.exchangeCode(clientId, clientSecret, codeOrUrl)

    fun clearAuthMessages() = engine.clearAuthMessages()
    fun logoutSpotify(eraseCredentialsToo: Boolean) = engine.logoutSpotify(eraseCredentialsToo)
    fun checkForGithubUpdates(repoInput: String) = engine.checkForUpdates(repoInput)
}
