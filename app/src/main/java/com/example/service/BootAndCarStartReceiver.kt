package com.example.service

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.SymphonyApp
import com.example.core.DiagnosticLogger

/**
 * Handles TS10 car head-unit cold boots, quickboot wakes, ACC-ON / ACC-OFF signals,
 * sleep wakes, car-kit Bluetooth A2DP-Sink / HFP-Client connections, and BT adapter power-on.
 * Filters out saved BLE LED controller ACL reconnects so LED strips never pop UI while driving.
 */
class BootAndCarStartReceiver : BroadcastReceiver() {

    companion object {
        private const val ACTION_A2DP_SINK_CONN =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private const val ACTION_HFP_CLIENT_CONN =
            "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? SymphonyApp ?: return
        val engine = app.syncEngine

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            "autochips.intent.action.QB_POWERON",
            "com.autochips.action.QB_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "com.ts.main.action.ACC_ON",
            "com.ts.MainUI.ACTION_ACC_ON",
            "com.ts.MainUI.START",
            "com.ts.main.action.POWER_ON",
            "com.ts.MainUI.POWER_ON",
            "com.ts.main.action.WAKEUP",
            "com.ts.can.ACC_ON",
            "com.ts.canbus.ACC_ON",
            "com.ts.car.ACC_ON",
            "com.ts.MainUI.ACC_ON",
            "com.ts.action.ACC_ON",
            "com.topway.action.ACC_ON",
            "android.intent.action.ACC_ON",
            "com.fyt.boot.ACCON",
            "com.qf.action.ACC_ON",
            "com.syu.ms.ACC_ON",
            "com.xyauto.broadcast.ACC_ON",
            "com.tw.acc.on" -> {
                DiagnosticLogger.log("BOOT", "Broadcast recibido: $action")
                startSyncServiceSynchronously(context)
                engine.launchFromBroadcastSynchronously(action)
                val pending = goAsync()
                engine.onCarStartedEvent(
                    triggerOpenUi = true,
                    reason = action,
                    onComplete = { pending.finish() },
                )
            }

            "com.ts.main.action.ACC_OFF",
            "com.ts.MainUI.ACTION_ACC_OFF",
            "com.ts.can.ACC_OFF",
            "com.ts.canbus.ACC_OFF",
            "com.ts.car.ACC_OFF",
            "com.ts.action.ACC_OFF",
            "com.topway.action.ACC_OFF",
            "android.intent.action.ACC_OFF",
            "com.fyt.boot.ACCOFF",
            "com.qf.action.ACC_OFF",
            "com.syu.ms.ACC_OFF",
            "com.xyauto.broadcast.ACC_OFF" -> {
                DiagnosticLogger.log("BOOT", "Broadcast recibido: $action")
                engine.onCarAccOff()
            }

            Intent.ACTION_POWER_CONNECTED -> {
                DiagnosticLogger.log("BOOT", "Broadcast recibido: $action")
                startSyncServiceSynchronously(context)
                engine.launchFromBroadcastSynchronously(action)
                val pending = goAsync()
                engine.onScreenOrUserWake(
                    reason = action,
                    requireExplicitSleep = false,
                    onComplete = { pending.finish() },
                )
            }

            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val deviceAddress = extractBtDeviceAddress(intent)
                if (engine.isSavedBleControllerAddress(deviceAddress)) {
                    // Own BLE LED strip reconnecting while driving — never treat as car ignition.
                    return
                }
                DiagnosticLogger.log("BOOT", "Broadcast recibido: $action (${deviceAddress?.takeLast(5) ?: "?"})")
                startSyncServiceSynchronously(context)
                engine.launchFromBroadcastSynchronously(action, sourceDeviceAddress = deviceAddress)
                val pending = goAsync()
                engine.onScreenOrUserWake(
                    reason = action,
                    sourceDeviceAddress = deviceAddress,
                    requireExplicitSleep = false,
                    onComplete = { pending.finish() },
                )
            }

            BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED -> {
                val connState = intent.getIntExtra(BluetoothAdapter.EXTRA_CONNECTION_STATE, -1)
                if (connState == BluetoothAdapter.STATE_CONNECTED) {
                    val deviceAddress = extractBtDeviceAddress(intent)
                    if (engine.isSavedBleControllerAddress(deviceAddress)) return
                    DiagnosticLogger.log("BOOT", "Broadcast recibido: BT_ADAPTER_CONNECTED")
                    startSyncServiceSynchronously(context)
                    engine.launchFromBroadcastSynchronously(action, sourceDeviceAddress = deviceAddress)
                    val pending = goAsync()
                    engine.onScreenOrUserWake(
                        reason = "bt_adapter_connected",
                        sourceDeviceAddress = deviceAddress,
                        requireExplicitSleep = false,
                        onComplete = { pending.finish() },
                    )
                }
            }

            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            ACTION_A2DP_SINK_CONN,
            ACTION_HFP_CLIENT_CONN -> {
                val connState = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                if (connState == BluetoothProfile.STATE_CONNECTED ||
                    connState == BluetoothProfile.STATE_CONNECTING
                ) {
                    val deviceAddress = extractBtDeviceAddress(intent)
                    if (engine.isSavedBleControllerAddress(deviceAddress)) return
                    DiagnosticLogger.log("BOOT", "Broadcast recibido: $action (st=$connState)")
                    startSyncServiceSynchronously(context)
                    engine.launchFromBroadcastSynchronously(action, sourceDeviceAddress = deviceAddress)
                    val pending = goAsync()
                    engine.onScreenOrUserWake(
                        reason = action,
                        sourceDeviceAddress = deviceAddress,
                        requireExplicitSleep = false,
                        onComplete = { pending.finish() },
                    )
                }
            }

            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (btState == BluetoothAdapter.STATE_ON) {
                    startSyncServiceSynchronously(context)
                    engine.launchFromBroadcastSynchronously("bluetooth_on")
                }
                engine.onBluetoothAdapterStateChanged(btState)
            }

            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_USER_PRESENT,
            "android.intent.action.DREAMING_STOPPED" -> {
                DiagnosticLogger.log("BOOT", "Broadcast recibido: $action")
                startSyncServiceSynchronously(context)
                engine.launchFromBroadcastSynchronously(action)
                val pending = goAsync()
                engine.onScreenOrUserWake(
                    reason = action,
                    requireExplicitSleep = false,
                    onComplete = { pending.finish() },
                )
            }

            Intent.ACTION_SCREEN_OFF -> {
                engine.onScreenOff()
            }
        }
    }

    private fun extractBtDeviceAddress(intent: Intent): String? {
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        return device?.address
    }

    private fun startSyncServiceSynchronously(context: Context) {
        // Always request foreground service synchronously inside onReceive before DataStore finishes
        // async load; SymphonySyncService safely handles self-stop if the user has no saved devices.
        SymphonySyncService.requestStart(context)
    }
}
