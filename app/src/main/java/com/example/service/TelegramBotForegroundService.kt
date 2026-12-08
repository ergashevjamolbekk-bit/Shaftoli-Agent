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
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.TelegramBotController

class TelegramBotForegroundService : Service() {

    companion object {
        const val ACTION_START_BOT = "com.example.action.START_TELEGRAM_BOT"
        const val ACTION_STOP_BOT = "com.example.action.STOP_TELEGRAM_BOT"
        private const val CHANNEL_ID = "telegram_bot_channel"
        private const val NOTIFICATION_ID = 4201
        private const val RESTART_REQUEST_CODE = 4202
        private const val WATCHDOG_REQUEST_CODE = 4203
        private const val WATCHDOG_INTERVAL_MS = 120_000L
        private const val TAG = "TelegramBotFgService"

        fun scheduleRestartIfEnabled(context: Context, delayMs: Long = 1_500L) {
            val appCtx = context.applicationContext
            if (!TelegramBotController.isBotPersistentlyEnabled(appCtx)) return
            runCatching {
                val restartIntent = Intent(appCtx, TelegramBotBootReceiver::class.java).apply {
                    action = TelegramBotBootReceiver.ACTION_RESTART_BOT
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    appCtx,
                    RESTART_REQUEST_CODE,
                    restartIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                Log.d(TAG, "Scheduled Telegram bot self-restart in ${delayMs}ms")
            }.onFailure { err ->
                Log.w(TAG, "Could not schedule restart alarm: ${err.message}")
            }
        }

        fun scheduleWatchdog(context: Context) {
            val appCtx = context.applicationContext
            if (!TelegramBotController.isBotPersistentlyEnabled(appCtx)) return
            runCatching {
                val intent = Intent(appCtx, TelegramBotBootReceiver::class.java).apply {
                    action = TelegramBotBootReceiver.ACTION_RESTART_BOT
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    WATCHDOG_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                am.setInexactRepeating(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS,
                    WATCHDOG_INTERVAL_MS,
                    pi,
                )
            }
        }

        fun cancelWatchdog(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                val intent = Intent(appCtx, TelegramBotBootReceiver::class.java).apply {
                    action = TelegramBotBootReceiver.ACTION_RESTART_BOT
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    WATCHDOG_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
                ) ?: return
                val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                am.cancel(pi)
            }
        }
    }

    @Volatile
    private var explicitUserStop = false
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        acquireWifiLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_BOT) {
            explicitUserStop = true
            cancelWatchdog(applicationContext)
            TelegramBotController.stopBot(applicationContext)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        explicitUserStop = false
        acquireWifiLock()
        scheduleWatchdog(applicationContext)

        val initialNotification = buildNotification(
            title = "Telegram AI Bot faol",
            text = "Chatlar fonda kuzatilmoqda...",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        TelegramBotController.attachServiceAndEnsurePolling(
            serviceContext = applicationContext,
            onNotificationUpdate = { title, text ->
                val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NOTIFICATION_ID, buildNotification(title, text))
            },
            onFatalStop = {
                explicitUserStop = true
                cancelWatchdog(applicationContext)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            },
        )
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep running even when the user swipes the app from Recents
        scheduleRestartIfEnabled(applicationContext)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseWifiLock()
        TelegramBotController.detachServicePollingOnly()
        if (!explicitUserStop) {
            scheduleRestartIfEnabled(applicationContext)
        }
        super.onDestroy()
    }

    private fun acquireWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) return
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockMode, "$TAG:PollingWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { err ->
            Log.w(TAG, "WifiLock acquire skipped: ${err.message}")
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
            wifiLock = null
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Telegram AI Bot",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Ilova yopiq bo'lganda ham Telegram chatlarga tezkor AI javob berish xizmati"
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, TelegramBotForegroundService::class.java).apply {
            action = ACTION_STOP_BOT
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
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "To'xtatish", stopPending)
            .build()
    }
}
