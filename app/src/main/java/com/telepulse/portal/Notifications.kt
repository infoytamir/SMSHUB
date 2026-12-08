package com.telepulse.portal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Notification channel setup and notification builders shared by
 * [MainActivity], [PortalBridge], [OtpCopyReceiver] and
 * [PortalKeepAliveService].
 *
 * Builders use [NotificationCompat] so the same code works from API 24 up.
 */
object Notifications {

    /**
     * Creates both channels if needed. Safe to call repeatedly; only the first
     * call after an install actually creates anything (API 26+).
     */
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        if (nm.getNotificationChannel(PortalConfig.CHANNEL_OTP) == null) {
            val otp = NotificationChannel(
                PortalConfig.CHANNEL_OTP,
                PortalConfig.CHANNEL_OTP_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = PortalConfig.CHANNEL_OTP_DESC
                enableVibration(true)
                setShowBadge(true)
            }
            nm.createNotificationChannel(otp)
        }

        if (nm.getNotificationChannel(PortalConfig.CHANNEL_SERVICE) == null) {
            val live = NotificationChannel(
                PortalConfig.CHANNEL_SERVICE,
                PortalConfig.CHANNEL_SERVICE_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = PortalConfig.CHANNEL_SERVICE_DESC
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(live)
        }
    }

    /** Low-importance ongoing notification used by the keep-alive service. */
    fun buildServiceNotification(context: Context, botName: String): Notification {
        ensureChannels(context)
        // Original: "SMS HUB · <botName>", or "SMS HUB · Live OTP Active".
        val title =
            if (botName.isNotEmpty()) "SMS HUB · $botName" else "SMS HUB · Live OTP Active"

        return builder(context, PortalConfig.CHANNEL_SERVICE)
            .setContentTitle(title)
            .setContentText("Running in background to keep your numbers & live OTPs active")
            .setContentIntent(launchIntent(context))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    /** Heads-up OTP notification with a one-tap Copy action. */
    fun buildOtpNotification(
        context: Context,
        serviceName: String,
        phone: String,
        otpCode: String
    ): Notification {
        ensureChannels(context)
        // Recovered from the original builder: title = "<service|SMS HUB> OTP: <code>",
        // body = "<phone> · Code: <code>" (or "OTP Code: <code>" when no phone).
        // The original tests with isBlank(), so whitespace-only values fall back.
        val titlePrefix = if (serviceName.isNotBlank()) serviceName else "SMS HUB"
        val title = "$titlePrefix OTP: $otpCode"
        val body =
            if (phone.isNotBlank()) "$phone · Code: $otpCode" else "OTP Code: $otpCode"
        val copyLabel = "Copy $otpCode"

        val copyIntent = Intent(context, OtpCopyReceiver::class.java).apply {
            action = PortalConfig.ACTION_COPY_OTP
            putExtra("otp_code", otpCode)
        }
        val copyPending = PendingIntent.getBroadcast(
            context,
            (System.currentTimeMillis() % 32_767).toInt(),
            copyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val built = builder(context, PortalConfig.CHANNEL_OTP)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(launchIntent(context))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addAction(0, copyLabel, copyPending)
            .build()

        // Original ORs the raw Notification flags with 0x0A, i.e.
        // FLAG_ONGOING_EVENT (2) | FLAG_ONLY_ALERT_ONCE (8).
        built.flags = built.flags or 0x0A
        return built
    }

    private fun builder(context: Context, channel: String): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channel)
            // Original small icon is R.mipmap.ic_launcher_dark (0x7f0c0001).
            .setSmallIcon(R.mipmap.ic_launcher_dark)

    /** PendingIntent that brings the portal back to the foreground. */
    private fun launchIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}