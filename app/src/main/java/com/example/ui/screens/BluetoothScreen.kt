package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ble.ColorOrder
import com.example.ble.ProtocolProfile
import com.example.ui.MainUiState
import com.example.ui.components.DiagnosticReporterCard
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CockpitBorder
import com.example.ui.theme.CockpitSurface
import com.example.ui.theme.CockpitSurfaceElevated
import com.example.ui.theme.CoralError
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.SpotifyGreen
import com.example.ui.theme.TextSecondary

@Composable
fun BluetoothScreen(
    state: MainUiState,
    isWidescreen: Boolean,
    hasOverlayPermission: Boolean,
    isIgnoringBatteryOpt: Boolean,
    hasNotificationListener: Boolean,
    onRequestScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectDevice: (String, String) -> Unit,
    onDisconnectDevice: (String) -> Unit,
    onDisconnectAll: () -> Unit,
    onFullResetControllers: () -> Unit,
    onRunRgbPrimaryTest: () -> Unit,
    onApplyHardwareColorOrder: (ColorOrder) -> Unit,
    onTestDevice: (String) -> Unit,
    onSelectProtocol: (ProtocolProfile) -> Unit,
    onSelectDeviceProtocol: (String, ProtocolProfile) -> Unit,
    onSelectColorOrder: (ColorOrder) -> Unit,
    onSelectDeviceColorOrder: (String, ColorOrder?) -> Unit,
    onSelectStrip7bColorOrder: (ColorOrder?) -> Unit,
    onSelectFootwell7eColorOrder: (ColorOrder?) -> Unit,
    onTogglePureCalibration: (Boolean) -> Unit,
    onStripBalanceChange: (Int) -> Unit,
    onToggleUltraStableLongStrips: (Boolean) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit,
    onToggleAutoOpenOnCarStart: (Boolean) -> Unit,
    onToggleAutoMinimizeAfterConnect: (Boolean) -> Unit,
    onToggleAutoEnableBluetooth: (Boolean) -> Unit,
    onToggleSyncRadioButtonColor: (Boolean) -> Unit,
    onEnableBluetoothNow: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onRequestNotificationListener: () -> Unit,
    onTestCarAutoStart: () -> Unit,
    onBuildDiagnosticReport: () -> String,
    onClearDiagnosticLogs: () -> Unit,
) {
    val ble = state.ble
    if (isWidescreen) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ConnectionStatusCard(
                    state = state,
                    onRequestScan = onRequestScan,
                    onStopScan = onStopScan,
                    onDisconnectDevice = onDisconnectDevice,
                    onDisconnectAll = onDisconnectAll,
                    onFullResetControllers = onFullResetControllers,
                    onTestDevice = onTestDevice,
                    onSelectDeviceProtocol = onSelectDeviceProtocol,
                    onSelectDeviceColorOrder = onSelectDeviceColorOrder,
                    onToggleAutoConnect = onToggleAutoConnect,
                    onToggleAutoOpenOnCarStart = onToggleAutoOpenOnCarStart,
                    onToggleAutoMinimizeAfterConnect = onToggleAutoMinimizeAfterConnect,
                    onToggleAutoEnableBluetooth = onToggleAutoEnableBluetooth,
                    onToggleSyncRadioButtonColor = onToggleSyncRadioButtonColor,
                    onEnableBluetoothNow = onEnableBluetoothNow,
                )
                HardwareLedLampConfigCard(
                    isConnected = ble.isConnected,
                    isBusy = state.playback.isResettingControllers || state.playback.isRunningColorTest,
                    strip7bColorOrder = state.prefs.strip7bColorOrder,
                    footwell7eColorOrder = state.prefs.footwell7eColorOrder,
                    onApplyHardwareColorOrder = onApplyHardwareColorOrder,
                    onSelectStrip7bColorOrder = onSelectStrip7bColorOrder,
                    onSelectFootwell7eColorOrder = onSelectFootwell7eColorOrder,
                    onRunRgbPrimaryTest = onRunRgbPrimaryTest,
                )
                Ts10AutoStartPermissionsCard(
                    hasOverlayPermission = hasOverlayPermission,
                    isIgnoringBatteryOpt = isIgnoringBatteryOpt,
                    hasNotificationListener = hasNotificationListener,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestBatteryExemption = onRequestBatteryExemption,
                    onRequestNotificationListener = onRequestNotificationListener,
                    onTestCarAutoStart = onTestCarAutoStart,
                )
                ColorCalibrationCard(
                    colorOrder = state.prefs.colorOrder,
                    pureCalibration = state.prefs.pureLedCalibration,
                    stripBalancePercent = state.prefs.stripBalancePercent,
                    ultraStableLongStrips = state.prefs.ultraStableLongStrips,
                    onSelectColorOrder = onSelectColorOrder,
                    onTogglePureCalibration = onTogglePureCalibration,
                    onStripBalanceChange = onStripBalanceChange,
                    onToggleUltraStableLongStrips = onToggleUltraStableLongStrips,
                )
                ProtocolSelectorCard(
                    selected = ble.selectedProfile,
                    detected = ble.detectedProfile,
                    onSelect = onSelectProtocol,
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DiagnosticReporterCard(
                    stats = state.diagnosticStats,
                    onBuildReport = onBuildDiagnosticReport,
                    onClearLogs = onClearDiagnosticLogs,
                )
                DiscoveredDevicesCard(
                    devices = ble.discoveredDevices,
                    isScanning = ble.isScanning,
                    devicesByAddress = ble.devicesByAddress.mapValues { it.value.status },
                    onConnect = onConnectDevice,
                    onDisconnectDevice = onDisconnectDevice,
                )
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ConnectionStatusCard(
                state = state,
                onRequestScan = onRequestScan,
                onStopScan = onStopScan,
                onDisconnectDevice = onDisconnectDevice,
                onDisconnectAll = onDisconnectAll,
                onFullResetControllers = onFullResetControllers,
                onTestDevice = onTestDevice,
                onSelectDeviceProtocol = onSelectDeviceProtocol,
                onSelectDeviceColorOrder = onSelectDeviceColorOrder,
                onToggleAutoConnect = onToggleAutoConnect,
                onToggleAutoOpenOnCarStart = onToggleAutoOpenOnCarStart,
                onToggleAutoMinimizeAfterConnect = onToggleAutoMinimizeAfterConnect,
                onToggleAutoEnableBluetooth = onToggleAutoEnableBluetooth,
                onToggleSyncRadioButtonColor = onToggleSyncRadioButtonColor,
                onEnableBluetoothNow = onEnableBluetoothNow,
            )
            HardwareLedLampConfigCard(
                isConnected = ble.isConnected,
                isBusy = state.playback.isResettingControllers || state.playback.isRunningColorTest,
                strip7bColorOrder = state.prefs.strip7bColorOrder,
                footwell7eColorOrder = state.prefs.footwell7eColorOrder,
                onApplyHardwareColorOrder = onApplyHardwareColorOrder,
                onSelectStrip7bColorOrder = onSelectStrip7bColorOrder,
                onSelectFootwell7eColorOrder = onSelectFootwell7eColorOrder,
                onRunRgbPrimaryTest = onRunRgbPrimaryTest,
            )
            DiagnosticReporterCard(
                stats = state.diagnosticStats,
                onBuildReport = onBuildDiagnosticReport,
                onClearLogs = onClearDiagnosticLogs,
            )
            Ts10AutoStartPermissionsCard(
                hasOverlayPermission = hasOverlayPermission,
                isIgnoringBatteryOpt = isIgnoringBatteryOpt,
                hasNotificationListener = hasNotificationListener,
                onRequestOverlayPermission = onRequestOverlayPermission,
                onRequestBatteryExemption = onRequestBatteryExemption,
                onRequestNotificationListener = onRequestNotificationListener,
                onTestCarAutoStart = onTestCarAutoStart,
            )
            DiscoveredDevicesCard(
                devices = ble.discoveredDevices,
                isScanning = ble.isScanning,
                devicesByAddress = ble.devicesByAddress.mapValues { it.value.status },
                onConnect = onConnectDevice,
                onDisconnectDevice = onDisconnectDevice,
            )
            ColorCalibrationCard(
                colorOrder = state.prefs.colorOrder,
                pureCalibration = state.prefs.pureLedCalibration,
                stripBalancePercent = state.prefs.stripBalancePercent,
                ultraStableLongStrips = state.prefs.ultraStableLongStrips,
                onSelectColorOrder = onSelectColorOrder,
                onTogglePureCalibration = onTogglePureCalibration,
                onStripBalanceChange = onStripBalanceChange,
                onToggleUltraStableLongStrips = onToggleUltraStableLongStrips,
            )
            ProtocolSelectorCard(
                selected = ble.selectedProfile,
                detected = ble.detectedProfile,
                onSelect = onSelectProtocol,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ConnectionStatusCard(
    state: MainUiState,
    onRequestScan: () -> Unit,
    onStopScan: () -> Unit,
    onDisconnectDevice: (String) -> Unit,
    onDisconnectAll: () -> Unit,
    onFullResetControllers: () -> Unit,
    onTestDevice: (String) -> Unit,
    onSelectDeviceProtocol: (String, ProtocolProfile) -> Unit,
    onSelectDeviceColorOrder: (String, ColorOrder?) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit,
    onToggleAutoOpenOnCarStart: (Boolean) -> Unit,
    onToggleAutoMinimizeAfterConnect: (Boolean) -> Unit,
    onToggleAutoEnableBluetooth: (Boolean) -> Unit,
    onToggleSyncRadioButtonColor: (Boolean) -> Unit,
    onEnableBluetoothNow: () -> Unit,
) {
    val ble = state.ble
    val activeNodes = ble.devicesByAddress.values.toList()
    var showFullResetDialog by remember { mutableStateOf(false) }
    val isResetting = state.playback.isResettingControllers
    val isRunningColorTest = state.playback.isRunningColorTest

    if (showFullResetDialog) {
        AlertDialog(
            onDismissRequest = { showFullResetDialog = false },
            containerColor = CockpitSurface,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.RestartAlt,
                    contentDescription = "Reseteo completo",
                    tint = CoralError,
                )
            },
            title = {
                Text(
                    text = "Reseteo completo de luces",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Esto apaga y enciende los controladores al 100%, envía el comando hardware de orden RGB (7E 00 08 01), hace un test Rojo → Verde → Azul para detectar tiras invertidas, deja la app en valores de fábrica (AUTO, RGB, Igualar Tiras 0%, brillo 100%) y borra la caché Bluetooth.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Se mantienen tu cuenta de Spotify y los permisos de la TS10.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpotifyGreen,
                    )
                    Text(
                        text = "Aviso: las cajas LEDCAR-01 no tienen comando BLE universal de fábrica para la intro multicolor ni para la memoria interna de cada sub-tira. Si en Rojo puro alguna tira sigue saliendo verde (GRB) o mantiene la intro multicolor al dar contacto, ajústalo en la app original LED LAMP o corta 12V durante 15 s.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberWarn,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showFullResetDialog = false
                        onFullResetControllers()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralError),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("confirm_full_reset_button"),
                ) {
                    Text("Resetear todo", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showFullResetDialog = false },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("cancel_full_reset_button"),
                ) {
                    Text("Cancelar", color = TextSecondary)
                }
            },
        )
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = CockpitSurface,
        border = BorderStroke(
            1.dp,
            when {
                !ble.isBluetoothEnabled -> AmberWarn.copy(alpha = 0.7f)
                ble.isConnected -> SpotifyGreen.copy(alpha = 0.6f)
                else -> CockpitBorder
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = when {
                            !ble.isBluetoothEnabled -> Icons.Rounded.BluetoothDisabled
                            ble.isConnected -> Icons.Rounded.BluetoothConnected
                            ble.isScanning -> Icons.Rounded.BluetoothSearching
                            else -> Icons.Rounded.Bluetooth
                        },
                        contentDescription = null,
                        tint = when {
                            !ble.isBluetoothEnabled -> AmberWarn
                            ble.isConnected -> SpotifyGreen
                            else -> NeonCyan
                        },
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = when {
                                !ble.isBluetoothEnabled -> "Bluetooth Apagado"
                                ble.connectedCount > 1 -> "${ble.connectedCount} Controladores LED Conectados"
                                ble.connectedCount == 1 -> "${ble.connectedName ?: "LEDCAR"} conectado"
                                else -> "Controladores Symphony BLE"
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = if (state.prefs.savedBleDevices.isNotEmpty()) {
                                "Guardados: ${state.prefs.savedBleDevices.joinToString(" + ") { it.name }}"
                            } else {
                                "Toca ambos LEDCAR-01 para conectarlos a la vez"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                    }
                }
            }

            if (!ble.isBluetoothEnabled) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = AmberWarn.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.65f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Activa el Bluetooth de la radio para conectar automáticamente puertas y reposapiés.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AmberWarn,
                        )
                        Button(
                            onClick = onEnableBluetoothNow,
                            colors = ButtonDefaults.buttonColors(containerColor = AmberWarn),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("ble_enable_now_button"),
                        ) {
                            Text(
                                text = "Activar Bluetooth ahora",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            if (activeNodes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    activeNodes.forEachIndexed { index, node ->
                        ActiveControllerItemCard(
                            index = index,
                            node = node,
                            globalSelectedProfile = ble.selectedProfile,
                            deviceOverrideProfile = state.prefs.deviceProfiles[node.address] ?: ProtocolProfile.AUTO,
                            deviceOverrideColorOrder = state.prefs.deviceColorOrders[node.address],
                            onTestDevice = onTestDevice,
                            onDisconnectDevice = onDisconnectDevice,
                            onSelectDeviceProtocol = onSelectDeviceProtocol,
                            onSelectDeviceColorOrder = onSelectDeviceColorOrder,
                        )
                    }
                }
            }

            if (ble.isConnected) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = CockpitSurfaceElevated,
                    border = BorderStroke(1.dp, CockpitBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "TX: ${ble.lastTxHex}",
                            style = MaterialTheme.typography.labelMedium,
                            color = NeonCyan,
                        )
                        Text(
                            text = "${ble.lastWriteLatencyMs} ms",
                            style = MaterialTheme.typography.labelMedium,
                            color = SpotifyGreen,
                        )
                    }
                }
            }

            if (!ble.statusMessage.isNullOrBlank()) {
                Text(
                    text = ble.statusMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CoralError,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Activar Bluetooth con la app",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Lo enciende automáticamente en Android ≤ 12 o lo solicita en 1 toque",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Switch(
                    checked = state.prefs.autoEnableBluetooth,
                    onCheckedChange = onToggleAutoEnableBluetooth,
                    modifier = Modifier.testTag("ble_autoenable_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Auto-conectar ambos al abrir",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.prefs.autoConnectBle,
                    onCheckedChange = onToggleAutoConnect,
                    modifier = Modifier.testTag("ble_autoconnect_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Abrir y conectar al arrancar el coche",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Recupera el último modo, brillo y color guardados",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Switch(
                    checked = state.prefs.autoOpenOnCarStart,
                    onCheckedChange = onToggleAutoOpenOnCarStart,
                    modifier = Modifier.testTag("ble_autoopen_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Volver al fondo tras conectar",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Al abrirse sola con el coche, se minimiza al conectar los LED y sigue en segundo plano",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Switch(
                    checked = state.prefs.autoMinimizeAfterCarConnect,
                    onCheckedChange = onToggleAutoMinimizeAfterConnect,
                    modifier = Modifier.testTag("ble_autominimize_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Botones de la radio a juego (TS10)",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = if (state.playback.isRadioButtonLedSupported) {
                            "Iluminación de botones sincronizada con el color de la canción"
                        } else {
                            "No detectado en este dispositivo (solo radios TS10 compatibles)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.playback.isRadioButtonLedSupported) SpotifyGreen else TextSecondary,
                    )
                }
                Switch(
                    checked = state.prefs.syncRadioButtonColor,
                    onCheckedChange = onToggleSyncRadioButtonColor,
                    enabled = state.playback.isRadioButtonLedSupported || state.prefs.syncRadioButtonColor,
                    modifier = Modifier.testTag("ts10_radio_led_sync_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = if (ble.isScanning) onStopScan else onRequestScan,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (ble.isScanning) AmberWarn else NeonCyan,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("ble_scan_button"),
                ) {
                    if (ble.isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.Black,
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.stop_scan), color = Color.Black, fontWeight = FontWeight.Bold)
                    } else {
                        Text(stringResource(R.string.scan_devices), color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }

                if (activeNodes.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onDisconnectAll,
                        border = BorderStroke(1.dp, CoralError),
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("ble_disconnect_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LinkOff,
                            contentDescription = null,
                            tint = CoralError,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.disconnect), color = CoralError)
                    }
                }
            }

            OutlinedButton(
                onClick = { showFullResetDialog = true },
                enabled = !isResetting && !isRunningColorTest,
                border = BorderStroke(1.dp, CoralError.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("full_reset_controllers_button"),
            ) {
                if (isResetting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = CoralError,
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Reseteando luces y controladores…",
                        color = CoralError,
                        fontWeight = FontWeight.SemiBold,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = "Reseteo completo de luces y controladores",
                        tint = CoralError,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Reseteo completo luces y controladores",
                        color = CoralError,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
