package com.telepulse.portal

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Low-importance foreground service that keeps the portal's "live OTP" session
 * alive while the app is backgrounded.
 *
 * Started with [ACTION_START] (carrying a `bot_name` extra) and stopped with
 * [ACTION_STOP].
 */
class PortalKeepAliveService : Service() {

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val botName = intent?.getStringExtra("bot_name").orEmpty().trim()

        Notifications.ensureChannels(this)
        val notification = Notifications.buildServiceNotification(this, botName)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            // Could not go foreground (e.g. permission revoked): bail out.
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /** `dataSync` time-limit callback (API 34+): stop cleanly when timed out. */
    override fun onTimeout(startId: Int) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = PortalConfig.ACTION_START_KEEPALIVE
        const val ACTION_STOP = PortalConfig.ACTION_STOP_KEEPALIVE

        /** Numeric id of the ongoing notification. */
        const val NOTIFICATION_ID = 1001

        /** Starts (or restarts) the keep-alive service for [botName]. */
        fun start(context: Context, botName: String) {
            val intent = Intent(context, PortalKeepAliveService::class.java).apply {
                action = ACTION_START
                putExtra("bot_name", botName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Stops the keep-alive service. */
        fun stop(context: Context) {
            ContextCompat.stopService(
                context,
                Intent(context, PortalKeepAliveService::class.java)
            )
        }
    }
}
