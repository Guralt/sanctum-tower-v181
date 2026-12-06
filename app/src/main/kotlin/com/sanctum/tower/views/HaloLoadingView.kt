package com.sanctum.tower.views

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.appcompat.widget.AppCompatImageView
import com.sanctum.tower.R

class HaloLoadingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private val rotateAnimator: ObjectAnimator = ObjectAnimator.ofFloat(this, View.ROTATION, 0f, 360f).apply {
        duration = 1800L
        interpolator = LinearInterpolator()
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
    }

    init {
        if (drawable == null) {
            setImageResource(R.drawable.ic_halo_loading)
        }
        scaleType = ScaleType.CENTER_INSIDE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimationState()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                if (rotateAnimator.isStarted || rotateAnimator.isRunning) {
                    rotateAnimator.cancel()
                }
                if (rotation != 0f) {
                    rotation = 0f
                }
            }
        } else {
            if (rotateAnimator.isStarted || rotateAnimator.isRunning) {
                rotateAnimator.cancel()
            }
            if (rotation != 0f) {
                rotation = 0f
            }
        }
        super.onDetachedFromWindow()
    }

    private fun updateAnimationState() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateAnimationState() }
            return
        }
        if (isAttachedToWindow && windowVisibility == VISIBLE && isShown) {
            if (!rotateAnimator.isStarted) {
                rotateAnimator.start()
            }
        } else {
            if (rotateAnimator.isStarted || rotateAnimator.isRunning) {
                rotateAnimator.cancel()
            }
            if (rotation != 0f) {
                rotation = 0f
            }
        }
    }
}
