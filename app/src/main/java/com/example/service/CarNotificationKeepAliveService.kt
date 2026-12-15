package com.example.service

import android.service.notification.NotificationListenerService
import com.example.SymphonyApp
import com.example.core.DiagnosticLogger

/**
 * Optional Android-system-bound listener for TS10 / Android 10+ head units:
 * when enabled in Android Notification Access settings, system_server binds
 * this service on boot and keeps our process / dynamic wake monitors alive
 * even if the head unit's launcher sweeps background apps on ACC-OFF.
 */
class CarNotificationKeepAliveService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        DiagnosticLogger.log("BOOT", "SysBind NotificationListener conectado")
        (application as? SymphonyApp)?.syncEngine?.onNotificationListenerConnected()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        DiagnosticLogger.log("BOOT", "SysBind NotificationListener desconectado")
    }
}
