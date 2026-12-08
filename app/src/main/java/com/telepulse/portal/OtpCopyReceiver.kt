package com.telepulse.portal

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Handles the OTP notification's "Copy" action: places the code on the system
 * clipboard and confirms with a toast.
 */
class OtpCopyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PortalConfig.ACTION_COPY_OTP) return

        val code = intent.getStringExtra("otp_code").orEmpty()
        if (code.isEmpty()) return

        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("SMSHUB_OTP", code))
        }

        Toast.makeText(context, "Copied OTP: $code", Toast.LENGTH_SHORT).show()
    }
}
