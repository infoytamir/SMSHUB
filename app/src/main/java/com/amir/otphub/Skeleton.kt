package com.amir.otphub

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * Small pulsing-placeholder helper for first-load screens. Every view tagged
 * `skel` breathes between two alphas with a per-block delay, which reads as a
 * lightweight shimmer without needing a custom shader.
 */
object Skeleton {

    fun start(root: ViewGroup) {
        root.visibility = View.VISIBLE
        var index = 0
        eachBlock(root) { block ->
            val anim = ObjectAnimator.ofFloat(block, View.ALPHA, 0.34f, 0.95f)
            anim.duration = 760
            anim.startDelay = (index++ * 85L) % 480
            anim.repeatCount = ValueAnimator.INFINITE
            anim.repeatMode = ValueAnimator.REVERSE
            anim.interpolator = AccelerateDecelerateInterpolator()
            block.setTag(R.id.skeleton_anim, anim)
            anim.start()
        }
    }

    fun stop(root: ViewGroup) {
        eachBlock(root) { block ->
            (block.getTag(R.id.skeleton_anim) as? Animator)?.cancel()
            block.setTag(R.id.skeleton_anim, null)
            block.alpha = 1f
        }
        root.visibility = View.GONE
    }

    private fun eachBlock(parent: ViewGroup, action: (View) -> Unit) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.tag == "skel") action(child)
            if (child is ViewGroup) eachBlock(child, action)
        }
    }
}
