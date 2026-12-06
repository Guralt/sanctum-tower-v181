package com.sanctum.tower.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import com.sanctum.tower.utils.HTarget

class BottomDockBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val clipPath = Path()
    private val rootLocation = IntArray(2)
    private val selfLocation = IntArray(2)

    private var rootContainer: ViewGroup? = null
    private var dockContainer: View? = null
    private var sourceLayout: BackdropCoordinatorLayout? = null
    private var isSnapshotPass = false
    private var pendingInvalidation = false

    val isLiveBlurSupported: Boolean
        get() = HTarget.S

    init {
        if (isLiveBlurSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radius = 18f * density
            setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width > 0 && view.height > 0 && !clipPath.isEmpty) {
                        outline.setPath(clipPath)
                    }
                }
            }
            clipToOutline = true
        } else {
            visibility = GONE
            setWillNotDraw(true)
        }
    }

    fun bindBackdropTarget(
        rootContainer: ViewGroup,
        dockContainer: View,
        sourceLayout: BackdropCoordinatorLayout
    ) {
        this.rootContainer = rootContainer
        this.dockContainer = dockContainer
        this.sourceLayout = sourceLayout
        if (!isLiveBlurSupported) return
        sourceLayout.onContentDrawn = {
            if (!isSnapshotPass && !pendingInvalidation && isAttachedToWindow) {
                pendingInvalidation = true
                postInvalidateOnAnimation()
            }
        }
        invalidateFromSource()
    }

    fun invalidateFromSource() {
        if (!isLiveBlurSupported || isSnapshotPass || !isAttachedToWindow) return
        pendingInvalidation = true
        postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            DockShapePath.build(w.toFloat(), h.toFloat(), density, inset = 0f, outPath = clipPath)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                invalidateOutline()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        pendingInvalidation = false
        if (!isLiveBlurSupported || isSnapshotPass) return
        val container = rootContainer ?: return
        val dock = dockContainer ?: return
        val src = sourceLayout
        if (width <= 0 || height <= 0) return

        isSnapshotPass = true
        src?.isBackdropSnapshotPass = true
        try {
            container.getLocationInWindow(rootLocation)
            getLocationInWindow(selfLocation)
            val dx = (rootLocation[0] - selfLocation[0]).toFloat()
            val dy = (rootLocation[1] - selfLocation[1]).toFloat()

            canvas.withTranslation(dx, dy) {
                container.background?.let { bg ->
                    bg.setBounds(0, 0, container.width, container.height)
                    bg.draw(this)
                }
                for (i in 0 until container.childCount) {
                    val child = container.getChildAt(i)
                    if (child === dock) break
                    if (!child.isVisible) continue
                    withTranslation(child.x, child.y) {
                        child.draw(this)
                    }
                }
            }
        } finally {
            src?.isBackdropSnapshotPass = false
            isSnapshotPass = false
        }
    }

    override fun onDetachedFromWindow() {
        sourceLayout?.onContentDrawn = null
        super.onDetachedFromWindow()
    }
}
