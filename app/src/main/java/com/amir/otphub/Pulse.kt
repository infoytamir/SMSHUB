package com.amir.otphub

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator

/**
 * Tiny animation helpers for the "Live" indicators.
 *
 * [breathe] softly pulses opacity (status dot, "Live" label, LIVE pills) and
 * [halo] emits an expanding ring behind the connection dot, so a connected
 * session reads as alive instead of a static green pixel.
 */
object Pulse {

    /** Alpha breathing. Safe to call repeatedly: it replaces the old animator. */
    fun breathe(view: View, minAlpha: Float = 0.55f, period: Long = 1300L) {
        stop(view)
        val anim = ObjectAnimator.ofFloat(view, View.ALPHA, 1f, minAlpha)
        anim.duration = period
        anim.repeatCount = ValueAnimator.INFINITE
        anim.repeatMode = ValueAnimator.REVERSE
        anim.interpolator = AccelerateDecelerateInterpolator()
        view.setTag(R.id.pulse_anim, anim)
        anim.start()
    }

    /** Expanding + fading halo ring behind [halo]. */
    fun halo(halo: View, period: Long = 1600L) {
        stop(halo)
        halo.alpha = 0f
        halo.scaleX = 0.55f
        halo.scaleY = 0.55f

        val growX = ObjectAnimator.ofFloat(halo, View.SCALE_X, 0.55f, 1.85f).apply {
            duration = period
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator()
        }
        val growY = ObjectAnimator.ofFloat(halo, View.SCALE_Y, 0.55f, 1.85f).apply {
            duration = period
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator()
        }
        val fade = ObjectAnimator.ofFloat(halo, View.ALPHA, 0.55f, 0f).apply {
            duration = period
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator()
        }
        val set = AnimatorSet().apply {
            playTogether(growX, growY, fade)
            start()
        }
        halo.setTag(R.id.pulse_anim, set)
    }

    /** Cancels the animator on [view] and restores its normal alpha/scale. */
    fun stop(view: View) {
        (view.getTag(R.id.pulse_anim) as? Animator)?.cancel()
        view.setTag(R.id.pulse_anim, null)
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
    }
}
