package com.example.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.SymphonyApp
import com.example.core.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SymphonySyncService : Service() {

    companion object {
        const val CHANNEL_ID = "symphony_sync_channel"
        const val NOTIF_ID = 401
        const val ACTION_STOP = "com.example.action.STOP_SYNC"

        @Volatile
        private var hasPendingForegroundStart: Boolean = false

        @Volatile
        private var isForegroundRunning: Boolean = false

        @Volatile
        private var pendingStopAfterStart: Boolean = false

        fun requestStart(context: Context) {
            pendingStopAfterStart = false
            val appCtx = context.applicationContext
            val serviceIntent = Intent(appCtx, SymphonySyncService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    hasPendingForegroundStart = true
                    appCtx.startForegroundService(serviceIntent)
                } else {
                    appCtx.startService(serviceIntent)
                }
            }.onFailure {
                hasPendingForegroundStart = false
            }
        }

        fun requestStop(context: Context) {
            if (hasPendingForegroundStart && !isForegroundRunning) {
                // Defer stop until onStartCommand invokes startForeground() so AMS never throws
                // ForegroundServiceDidNotStartInTimeException.
                pendingStopAfterStart = true
                return
            }
            pendingStopAfterStart = false
            if (!isForegroundRunning) return
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, SymphonySyncService::class.java))
            }
            isForegroundRunning = false
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var observerJob: Job? = null
    private var wakeMonitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifyElapsedMs: Long = 0L

    private data class NotifSnapshot(
        val title: String,
        val bleConnected: Boolean,
        val bleName: String?,
        val syncEnabled: Boolean,
    )

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as SymphonyApp
        createNotificationChannel()

        val initialNotif = buildNotification("SymphonySync en segundo plano", "Sincronización LED activa")
        startForegroundSafely(app, initialNotif)

        if (intent?.action == ACTION_STOP || pendingStopAfterStart) {
            pendingStopAfterStart = false
            if (intent?.action == ACTION_STOP) {
                app.syncEngine.setSyncEnabled(false)
            }
            androidx.core.app.ServiceCompat.stopForeground(
                this,
                androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE,
            )
            isForegroundRunning = false
            hasPendingForegroundStart = false
            stopSelf(startId)
            return START_NOT_STICKY
        }

        acquireWakeLock()

        if (observerJob == null) {
            observerJob = serviceScope.launch {
                combine(
                    app.syncEngine.playback,
                    app.syncEngine.bleState,
                    app.syncEngine.prefs,
                ) { playback, ble, prefs ->
                    val title = playback.track?.let { "${it.title} — ${it.artist}" }
                        ?: if (prefs.syncEnabled) "Esperando música en Spotify" else "Control manual LED activo"
                    NotifSnapshot(
                        title = title,
                        bleConnected = ble.isConnected,
                        bleName = ble.connectedName,
                        syncEnabled = prefs.syncEnabled,
                    )
                }
                    .distinctUntilChanged()
                    .collect { snap ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastNotifyElapsedMs < 800L && lastNotifyElapsedMs != 0L) {
                            // Keep binder traffic minimal on TS10 SystemUI
                            return@collect
                        }
                        lastNotifyElapsedMs = now
                        val sub = if (snap.bleConnected) {
                            "${snap.bleName ?: "LED Symphony"} • ${if (snap.syncEnabled) "Sync en vivo" else "Manual"}"
                        } else {
                            "Buscando tira LED…"
                        }
                        val nm = getSystemService(NotificationManager::class.java)
                        nm.notify(NOTIF_ID, buildNotification(snap.title, sub))
                    }
            }
        }

        if (wakeMonitorJob == null) {
            wakeMonitorJob = startCarWakeMonitor(app)
        }

        return START_STICKY
    }

    private fun startForegroundSafely(app: SymphonyApp, notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val hasBtPerm = app.syncEngine.bleManager.hasBleConnectPermission() ||
                    app.syncEngine.bleManager.hasBleScanPermission()
                val fgsType = if (hasBtPerm) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }
                startForeground(NOTIF_ID, notification, fgsType)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    startForeground(
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    )
                }.onFailure {
                    runCatching { startForeground(NOTIF_ID, notification) }
                }
            } else {
                runCatching { startForeground(NOTIF_ID, notification) }
            }
        }
        isForegroundRunning = true
        hasPendingForegroundStart = false
    }

    /**
     * Monitors TS10 screen interactive edges AND wall-clock jumps caused by deep Suspend-to-RAM
     * sleep when the car is turned off and turned back on later.
     */
    private fun startCarWakeMonitor(app: SymphonyApp): Job = serviceScope.launch {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        var lastTickWallMs = System.currentTimeMillis()
        var lastHeartbeatSaveMs = 0L
        var nonInteractiveSinceWallMs = 0L
        var sleepArmed = false
        app.syncEngine.recordServiceAliveHeartbeat()

        while (isActive) {
            delay(1500L)
            val nowWall = System.currentTimeMillis()
            val gapMs = nowWall - lastTickWallMs
            lastTickWallMs = nowWall

            val interactive = pm?.isInteractive != false

            // 1) CPU froze in Suspend-to-RAM (ACC OFF) for >= 5s and just resumed
            if (gapMs >= 5_000L) {
                nonInteractiveSinceWallMs = 0L
                sleepArmed = false
                app.syncEngine.recordServiceAliveHeartbeat()
                lastHeartbeatSaveMs = nowWall
                if (interactive) {
                    app.syncEngine.onCarWakeFromServiceMonitor(
                        reason = "suspend_resume_${gapMs / 1000}s",
                    )
                } else {
                    app.syncEngine.markCarEnteredSleep()
                    sleepArmed = true
                    nonInteractiveSinceWallMs = nowWall - gapMs
                }
                continue
            }

            if (nowWall - lastHeartbeatSaveMs >= 4_000L) {
                lastHeartbeatSaveMs = nowWall
                app.syncEngine.recordServiceAliveHeartbeat()
            }

            // 2) Display turned off (e.g. parked/ACC off) for >= 5s, then turned back on
            if (!interactive) {
                if (nonInteractiveSinceWallMs == 0L) {
                    nonInteractiveSinceWallMs = nowWall
                } else if (!sleepArmed && (nowWall - nonInteractiveSinceWallMs) >= 5_000L) {
                    sleepArmed = true
                    app.syncEngine.markCarEnteredSleep()
                }
            } else {
                if (sleepArmed) {
                    sleepArmed = false
                    nonInteractiveSinceWallMs = 0L
                    app.syncEngine.onCarWakeFromServiceMonitor(reason = "screen_interactive_wake")
                } else {
                    nonInteractiveSinceWallMs = 0L
                }
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SymphonySync::LedSyncLock").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L) // 6 hours max safety timeout per drive session
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun buildNotification(title: String, subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, SymphonySyncService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentPending)
            .addAction(0, getString(R.string.notif_stop_action), stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = application as? SymphonyApp ?: return
        val saved = app.syncEngine.prefs.value
        if (saved.autoOpenOnCarStart || (saved.autoConnectBle && saved.savedBleDevices.isNotEmpty())) {
            DiagnosticLogger.log("BOOT", "Service onTaskRemoved -> programando reinicio")
            val restartIntent = Intent(applicationContext, SymphonySyncService::class.java)
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(
                    applicationContext,
                    402,
                    restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                )
            } else {
                PendingIntent.getService(
                    applicationContext,
                    402,
                    restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 1200L,
                pi,
            )
        }
    }

    override fun onDestroy() {
        isForegroundRunning = false
        hasPendingForegroundStart = false
        pendingStopAfterStart = false
        observerJob?.cancel()
        wakeMonitorJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
