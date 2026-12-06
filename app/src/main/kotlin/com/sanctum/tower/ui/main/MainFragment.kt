package com.sanctum.tower.ui.main

import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sanctum.tower.R
import com.sanctum.tower.extensions.isLandscape
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun rememberBottomDockPaddingDp(): Dp {
    val context = LocalContext.current
    val mainActivity = remember(context) { context.findMainActivity() }
    val clearancePx = if (mainActivity != null) {
        val value by mainActivity.bottomDockClearance.collectAsState()
        value
    } else {
        0
    }
    return with(LocalDensity.current) { clearancePx.toDp() }.coerceAtLeast(0.dp)
}

private tailrec fun Context.findMainActivity(): MainActivity? = when (this) {
    is MainActivity -> this
    is ContextWrapper -> baseContext.findMainActivity()
    else -> null
}

abstract class MainFragment : Fragment() {
    protected val activity: MainActivity get() = requireActivity() as MainActivity

    protected fun View.alignCenterToHaloMotif(rootContainer: View) {
        val targetView = this
        val haloView = activity.findViewById<View>(R.id.halo_motif)

        fun updatePosition() {
            if (!isAdded) return
            val halo = haloView ?: return
            if (halo.width <= 0 || halo.height <= 0 || rootContainer.width <= 0 || rootContainer.height <= 0) {
                return
            }
            val haloPos = IntArray(2)
            val rootPos = IntArray(2)
            halo.getLocationInWindow(haloPos)
            rootContainer.getLocationInWindow(rootPos)
            val haloCenterY = haloPos[1] + halo.height * 0.5f
            val rootCenterY = rootPos[1] + rootContainer.height * 0.5f
            val targetTranslationY = haloCenterY - rootCenterY
            if (abs(targetView.translationY - targetTranslationY) > 0.5f) {
                targetView.translationY = targetTranslationY
            }
        }

        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePosition()
        }
        rootContainer.addOnLayoutChangeListener(layoutListener)
        haloView?.addOnLayoutChangeListener(layoutListener)
        viewLifecycleOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                rootContainer.removeOnLayoutChangeListener(layoutListener)
                haloView?.removeOnLayoutChangeListener(layoutListener)
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                activity.bottomDockClearance.collect {
                    updatePosition()
                }
            }
        }
        targetView.post { updatePosition() }
    }

    protected fun View.applyBottomDockPadding(extraBottomPx: Int = 0) {
        val targetView = this
        val baseBottom = targetView.paddingBottom
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                activity.bottomDockClearance.collect { clearance ->
                    if (!activity.isLandscape) {
                        val targetBottom = baseBottom + clearance + extraBottomPx
                        if (targetView.paddingBottom != targetBottom) {
                            targetView.setPaddingRelative(
                                targetView.paddingStart,
                                targetView.paddingTop,
                                targetView.paddingEnd,
                                targetBottom
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    protected fun rememberBottomDockPaddingDp(): Dp =
        com.sanctum.tower.ui.main.rememberBottomDockPaddingDp()
}