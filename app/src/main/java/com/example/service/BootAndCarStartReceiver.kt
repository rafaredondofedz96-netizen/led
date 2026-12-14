package com.example.service

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.SymphonyApp
import com.example.core.DiagnosticLogger

/**
 * Handles TS10 car head-unit cold boots, quickboot wakes, ACC-ON / ACC-OFF signals,
 * sleep wakes, user unlock, and Bluetooth adapter power-on. Starts SymphonySyncService
 * synchronously inside onReceive so TS10 grants immediate foreground priority.
 */
class BootAndCarStartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? SymphonyApp ?: return
        val engine = app.syncEngine

        DiagnosticLogger.log("BOOT", "Broadcast recibido: $action")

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
                engine.onCarAccOff()
            }

            Intent.ACTION_POWER_CONNECTED -> {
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
                startSyncServiceSynchronously(context)
                engine.launchFromBroadcastSynchronously(action)
                val pending = goAsync()
                engine.onScreenOrUserWake(
                    reason = action,
                    requireExplicitSleep = false,
                    onComplete = { pending.finish() },
                )
            }

            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                val connState = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                if (connState == BluetoothProfile.STATE_CONNECTED ||
                    connState == BluetoothProfile.STATE_CONNECTING
                ) {
                    startSyncServiceSynchronously(context)
                    engine.launchFromBroadcastSynchronously(action)
                    val pending = goAsync()
                    engine.onScreenOrUserWake(
                        reason = action,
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

    private fun startSyncServiceSynchronously(context: Context) {
        // Always request foreground service synchronously inside onReceive before DataStore finishes
        // async load; SymphonySyncService safely handles self-stop if the user has no saved devices.
        SymphonySyncService.requestStart(context)
    }
}
