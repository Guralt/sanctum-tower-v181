package com.sanctum.tower.terminal

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.databinding.BottomSheetTerminalSessionsBinding
import com.sanctum.tower.databinding.ItemTerminalSessionRowBinding
import com.sanctum.tower.utils.HTarget
import kotlin.math.min
import kotlin.math.roundToInt

class VeritasSessionsOverlayController(
    private val context: Context,
    private val onSelectSession: (Int) -> Unit,
    private val onCloseSession: (Int) -> Unit,
    private val onCreateNewSession: () -> Unit,
    private val onOpenSsh: () -> Unit
) {

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootContainer: FrameLayout? = null
    private var sheetBinding: BottomSheetTerminalSessionsBinding? = null

    val isShowing: Boolean
        get() = rootContainer != null

    fun show(
        sessions: List<VeritasTerminalService.SessionEntry>,
        activeSessionId: Int?
    ): Boolean {
        if (sessions.isEmpty()) {
            dismiss()
            return false
        }
        if (!AutoClickPermissions.checkOverlayAttachable(context).attachable) {
            return false
        }
        val existingBinding = sheetBinding
        if (rootContainer != null && existingBinding != null) {
            populateRows(existingBinding, sessions, activeSessionId)
            return true
        }

        val themedContext = ContextThemeWrapper(context, R.style.Theme_SanctumTower_Terminal)
        val inflater = LayoutInflater.from(themedContext)

        val backdrop = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismiss()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(0x88040914.toInt())
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            setOnClickListener { dismiss() }
        }

        val binding = BottomSheetTerminalSessionsBinding.inflate(inflater, backdrop, false)
        binding.root.setBackgroundResource(R.drawable.bg_terminal_glass_card)
        binding.root.isClickable = true
        binding.btnDismissSessions.isVisible = true
        binding.btnDismissSessions.setOnClickListener { dismiss() }
        binding.btnNewSession.setOnClickListener {
            dismiss()
            onCreateNewSession()
        }
        binding.btnSshSessions.setOnClickListener {
            dismiss()
            onOpenSsh()
        }
        binding.layoutOverlayPermissionHint.isVisible = false

        val dm = context.resources.displayMetrics
        val horizontalMarginPx = (16f * dm.density).roundToInt()
        val verticalMarginPx = (24f * dm.density).roundToInt()
        val maxCardWidthPx = (420f * dm.density).roundToInt()
        val cardWidth = min(maxCardWidthPx, dm.widthPixels - horizontalMarginPx * 2)
            .coerceAtLeast(WindowManager.LayoutParams.WRAP_CONTENT)

        val cardLp = FrameLayout.LayoutParams(
            cardWidth,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ).apply {
            setMargins(horizontalMarginPx, verticalMarginPx, horizontalMarginPx, verticalMarginPx)
        }
        backdrop.addView(binding.root, cardLp)

        populateRows(binding, sessions, activeSessionId)

        val windowType = if (HTarget.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val attached = runCatching {
            windowManager.addView(backdrop, params)
            backdrop.requestFocus()
            true
        }.onFailure { t ->
            Log.e(TAG, "Failed to attach Veritas sessions overlay", t)
        }.getOrDefault(false)

        if (attached) {
            rootContainer = backdrop
            sheetBinding = binding
        }
        return attached
    }

    fun updateIfShowing(
        sessions: List<VeritasTerminalService.SessionEntry>,
        activeSessionId: Int?
    ) {
        val binding = sheetBinding ?: return
        if (rootContainer == null) return
        if (sessions.isEmpty()) {
            dismiss()
            return
        }
        populateRows(binding, sessions, activeSessionId)
    }

    fun dismiss() {
        val container = rootContainer ?: return
        rootContainer = null
        sheetBinding = null
        runCatching { windowManager.removeViewImmediate(container) }
            .onFailure { runCatching { windowManager.removeView(container) } }
    }

    private fun populateRows(
        binding: BottomSheetTerminalSessionsBinding,
        sessions: List<VeritasTerminalService.SessionEntry>,
        activeSessionId: Int?
    ) {
        val inflater = LayoutInflater.from(binding.root.context)
        binding.sessionsListContainer.removeAllViews()
        val canClose = sessions.size > 1
        for (entry in sessions) {
            val rowBinding = ItemTerminalSessionRowBinding.inflate(
                inflater,
                binding.sessionsListContainer,
                false
            )
            val isActive = entry.id == activeSessionId
            rowBinding.root.setBackgroundResource(
                if (isActive) R.drawable.bg_terminal_session_row_selected
                else R.drawable.bg_terminal_session_row
            )
            rowBinding.tvSessionLabel.text = entry.label
            rowBinding.tvSessionActive.isVisible = isActive
            ImageViewCompat.setImageTintList(
                rowBinding.ivSessionIcon,
                ColorStateList.valueOf(if (isActive) 0xFF5CC8FF.toInt() else 0xFF9CB4D4.toInt())
            )
            rowBinding.btnCloseSession.isVisible = canClose
            rowBinding.btnCloseSession.isEnabled = canClose
            rowBinding.root.setOnClickListener {
                dismiss()
                onSelectSession(entry.id)
            }
            rowBinding.btnCloseSession.setOnClickListener {
                onCloseSession(entry.id)
            }
            binding.sessionsListContainer.addView(rowBinding.root)
        }
    }

    companion object {
        private const val TAG = "VeritasSessionsOverlay"
    }
}
