package com.example

import android.app.Application
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.example.ble.SymphonyBleManager
import com.example.core.SyncEngine
import com.example.data.PrefsStore
import com.example.service.BootAndCarStartReceiver
import com.example.spotify.SpotifyRepository

class SymphonyApp : Application() {

    lateinit var prefsStore: PrefsStore
        private set
    lateinit var bleManager: SymphonyBleManager
        private set
    lateinit var spotifyRepository: SpotifyRepository
        private set
    lateinit var syncEngine: SyncEngine
        private set

    private var runtimeCarWakeReceiver: BootAndCarStartReceiver? = null

    override fun onCreate() {
        super.onCreate()
        prefsStore = PrefsStore(this)
        bleManager = SymphonyBleManager(this)
        spotifyRepository = SpotifyRepository(prefsStore)
        syncEngine = SyncEngine(
            appContext = this,
            prefsStore = prefsStore,
            bleManager = bleManager,
            spotifyRepository = spotifyRepository,
        )
        registerCarWakeReceiver()
        syncEngine.checkColdBootAutoStart()
    }

    private fun registerCarWakeReceiver() {
        val receiver = BootAndCarStartReceiver()
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction("android.intent.action.DREAMING_STOPPED")
            addAction("com.ts.main.action.ACC_ON")
            addAction("com.ts.main.action.ACC_OFF")
            addAction("com.ts.MainUI.ACTION_ACC_ON")
            addAction("com.ts.MainUI.ACTION_ACC_OFF")
            addAction("com.ts.MainUI.START")
            addAction("com.ts.main.action.POWER_ON")
            addAction("com.ts.MainUI.POWER_ON")
            addAction("com.ts.main.action.WAKEUP")
            addAction("com.ts.can.ACC_ON")
            addAction("com.ts.can.ACC_OFF")
            addAction("com.ts.canbus.ACC_ON")
            addAction("com.ts.canbus.ACC_OFF")
            addAction("com.ts.car.ACC_ON")
            addAction("com.ts.car.ACC_OFF")
            addAction("com.ts.MainUI.ACC_ON")
            addAction("com.ts.action.ACC_ON")
            addAction("com.ts.action.ACC_OFF")
            addAction("com.topway.action.ACC_ON")
            addAction("com.topway.action.ACC_OFF")
            addAction("android.intent.action.ACC_ON")
            addAction("android.intent.action.ACC_OFF")
            addAction("com.fyt.boot.ACCON")
            addAction("com.fyt.boot.ACCOFF")
            addAction("com.qf.action.ACC_ON")
            addAction("com.qf.action.ACC_OFF")
            addAction("com.syu.ms.ACC_ON")
            addAction("com.syu.ms.ACC_OFF")
            addAction("com.xyauto.broadcast.ACC_ON")
            addAction("com.xyauto.broadcast.ACC_OFF")
            addAction("com.tw.acc.on")
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            runtimeCarWakeReceiver = receiver
        }
    }

    override fun onTerminate() {
        runtimeCarWakeReceiver?.let { runCatching { unregisterReceiver(it) } }
        runtimeCarWakeReceiver = null
        bleManager.shutdown()
        super.onTerminate()
    }
}
