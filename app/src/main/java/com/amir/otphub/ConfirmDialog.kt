package com.amir.otphub

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * One theme-matched confirmation card for every destructive action (sign out,
 * release numbers, forget a key). Replaces the stock platform dialog so the
 * popups keep the app's warm dark surface, accent and rounded corners.
 */
object ConfirmDialog {

    fun show(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        iconRes: Int = R.drawable.ic_shield,
        danger: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_confirm, null)
        val dialog = AlertDialog.Builder(context).setView(view).create()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.62f)
        }

        val accent = Color.parseColor(if (danger) "#E5533D" else "#F2743F")
        val iconWrap = view.findViewById<View>(R.id.dlg_icon_wrap)
        val icon = view.findViewById<ImageView>(R.id.dlg_icon)
        val confirm = view.findViewById<TextView>(R.id.dlg_confirm)

        view.findViewById<TextView>(R.id.dlg_title).text = title
        view.findViewById<TextView>(R.id.dlg_message).text = message
        confirm.text = confirmLabel

        icon.setImageResource(iconRes)
        icon.imageTintList = ColorStateList.valueOf(accent)
        iconWrap.backgroundTintList = ColorStateList.valueOf(
            Color.argb(48, Color.red(accent), Color.green(accent), Color.blue(accent))
        )
        confirm.setBackgroundResource(
            if (danger) R.drawable.bg_dialog_confirm_danger
            else R.drawable.bg_dialog_confirm
        )

        view.findViewById<View>(R.id.dlg_cancel).setOnClickListener { dialog.dismiss() }
        confirm.setOnClickListener {
            dialog.dismiss()
            onConfirm()
        }

        dialog.setOnShowListener {
            val card = view.findViewById<View>(R.id.dlg_card)
            card.alpha = 0f
            card.scaleX = 0.92f
            card.scaleY = 0.92f
            card.animate()
                .alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(200)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }

        dialog.show()
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.88f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
