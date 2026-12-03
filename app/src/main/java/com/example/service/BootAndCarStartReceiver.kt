package com.example.service

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.SymphonyApp

/**
 * Handles TS10 car head-unit cold boots, quickboot wakes, ACC-ON / ACC-OFF signals,
 * sleep wakes, and Bluetooth adapter power-on so SymphonySync wakes reliably on car start
 * without ever interrupting other foreground apps during a drive.
 */
class BootAndCarStartReceiver : BroadcastReceiver() {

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
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "com.ts.main.action.ACC_ON",
            "android.intent.action.ACC_ON",
            "com.fyt.boot.ACCON",
            "com.qf.action.ACC_ON",
            "com.syu.ms.ACC_ON",
            "com.xyauto.broadcast.ACC_ON",
            "com.tw.acc.on" -> {
                val pending = goAsync()
                engine.onCarStartedEvent(
                    triggerOpenUi = true,
                    reason = action,
                    onComplete = { pending.finish() },
                )
            }

            "com.ts.main.action.ACC_OFF",
            "android.intent.action.ACC_OFF",
            "com.fyt.boot.ACCOFF",
            "com.qf.action.ACC_OFF",
            "com.syu.ms.ACC_OFF" -> {
                engine.onCarAccOff()
            }

            Intent.ACTION_POWER_CONNECTED -> {
                val pending = goAsync()
                engine.onCarStartedEvent(
                    triggerOpenUi = false,
                    reason = action,
                    onComplete = { pending.finish() },
                )
            }

            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                engine.onBluetoothAdapterStateChanged(btState)
            }

            Intent.ACTION_SCREEN_ON -> {
                val pending = goAsync()
                engine.onScreenOrUserWake(
                    onComplete = { pending.finish() },
                )
            }

            Intent.ACTION_SCREEN_OFF -> {
                engine.onScreenOff()
            }
        }
    }
}
