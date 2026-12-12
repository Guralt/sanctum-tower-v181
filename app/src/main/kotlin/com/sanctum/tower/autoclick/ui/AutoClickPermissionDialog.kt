package com.sanctum.tower.autoclick.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewTreeObserver
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickProjectionActivity
import com.sanctum.tower.databinding.DialogAutoclickPermissionsBinding
import com.sanctum.tower.utils.HTarget

class AutoClickPermissionDialog(
    private val context: Context,
    private val onRequestPostNotifications: (() -> Unit)? = null,
    private val onDismissed: () -> Unit = {}
) {

    private var dialog: AlertDialog? = null
    private var binding: DialogAutoclickPermissionsBinding? = null
    private var focusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null
    private var focusedDecorView: View? = null

    fun show() {
        val b = DialogAutoclickPermissionsBinding.inflate(LayoutInflater.from(context))
        binding = b

        b.btnGrantA11y.setOnClickListener {
            AutoClickPermissions.openAccessibilitySettings(context)
        }
        b.btnGrantOverlay.setOnClickListener {
            AutoClickPermissions.openOverlaySettings(context)
        }
        b.btnGrantOemFloat.setOnClickListener {
            AutoClickPermissions.openOemFloatingWindowSettings(context)
        }
        b.btnGrantNotif.setOnClickListener {
            if (HTarget.T && onRequestPostNotifications != null) {
                onRequestPostNotifications.invoke()
            } else {
                AutoClickPermissions.openNotificationSettings(context)
            }
        }
        b.btnGrantProj.setOnClickListener {
            AutoClickProjectionActivity.requestProjection(context) {
                refresh()
            }
        }

        refresh()

        val shown = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.autoclick_perm_title)
            .setView(b.root)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener {
                detachWindowFocusListener()
                dialog = null
                binding = null
                onDismissed()
            }
            .show()

        dialog = shown
        attachWindowFocusListener(shown)
    }

    private fun attachWindowFocusListener(targetDialog: AlertDialog) {
        detachWindowFocusListener()
        val decor = targetDialog.window?.decorView ?: return
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) {
                refresh()
            }
        }
        if (decor.viewTreeObserver.isAlive) {
            decor.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            focusedDecorView = decor
            focusListener = listener
        }
    }

    private fun detachWindowFocusListener() {
        val listener = focusListener
        val decor = focusedDecorView
        if (listener != null && decor != null && decor.viewTreeObserver.isAlive) {
            decor.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
        focusListener = null
        focusedDecorView = null
    }

    fun refresh() {
        val b = binding ?: return
        val st = AutoClickPermissions.check(context)

        b.tvPermA11yStatus.setText(
            if (st.accessibilityGranted) R.string.autoclick_perm_granted
            else R.string.autoclick_perm_missing
        )
        b.tvPermA11yStatus.setTextColor(
            context.getColor(
                if (st.accessibilityGranted) R.color.color_sanctum_halo else R.color.md_theme_error
            )
        )
        b.btnGrantA11y.isEnabled = !st.accessibilityGranted

        val attachCheck = st.overlayAttachCheck
        val oemBlockedOnly = attachCheck.canDrawOverlays && !attachCheck.attachable
        when {
            attachCheck.attachable -> {
                b.tvPermOverlayStatus.setText(R.string.autoclick_perm_granted)
                b.tvPermOverlayStatus.setTextColor(context.getColor(R.color.color_sanctum_halo))
            }
            oemBlockedOnly -> {
                b.tvPermOverlayStatus.setText(R.string.autoclick_perm_oem_float_blocked)
                b.tvPermOverlayStatus.setTextColor(context.getColor(R.color.md_theme_error))
            }
            else -> {
                b.tvPermOverlayStatus.setText(R.string.autoclick_perm_missing)
                b.tvPermOverlayStatus.setTextColor(context.getColor(R.color.md_theme_error))
            }
        }
        b.btnGrantOverlay.isEnabled = !attachCheck.canDrawOverlays
        val showOemFloatBtn = AutoClickPermissions.isOemFloatingWindowDevice() || oemBlockedOnly
        b.btnGrantOemFloat.visibility = if (showOemFloatBtn) View.VISIBLE else View.GONE

        b.tvPermNotifStatus.setText(
            if (st.notificationsGranted) R.string.autoclick_perm_granted
            else R.string.autoclick_perm_missing
        )
        b.tvPermNotifStatus.setTextColor(
            context.getColor(
                if (st.notificationsGranted) R.color.color_sanctum_halo else R.color.md_theme_onSurfaceVariant
            )
        )
        b.btnGrantNotif.isEnabled = !st.notificationsGranted

        b.tvPermProjStatus.setText(
            if (st.projectionGranted) R.string.autoclick_perm_granted
            else R.string.autoclick_perm_optional_runtime
        )
        b.tvPermProjStatus.setTextColor(
            context.getColor(
                if (st.projectionGranted) R.color.color_sanctum_halo else R.color.md_theme_onSurfaceVariant
            )
        )
    }

    fun isShowing(): Boolean = dialog?.isShowing == true

    fun dismiss() {
        dialog?.dismiss()
    }
}
