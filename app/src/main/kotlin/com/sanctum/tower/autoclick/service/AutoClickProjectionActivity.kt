package com.sanctum.tower.autoclick.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.detection.AutoClickProjectionHolder
import com.sanctum.tower.utils.HUI

class AutoClickProjectionActivity : AppCompatActivity() {

    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AutoClickProjectionHolder.setGrant(result.resultCode, result.data)
            onResultCallback?.invoke(true)
        } else {
            AutoClickProjectionHolder.clear()
            HUI.showToast(R.string.autoclick_projection_denied)
            onResultCallback?.invoke(false)
        }
        onResultCallback = null
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr == null) {
            HUI.showToast(R.string.autoclick_projection_denied)
            onResultCallback?.invoke(false)
            onResultCallback = null
            finish()
            return
        }
        launcher.launch(mgr.createScreenCaptureIntent())
    }

    companion object {
        @Volatile
        private var onResultCallback: ((Boolean) -> Unit)? = null

        fun requestProjection(context: Context, onResult: (Boolean) -> Unit) {
            if (AutoClickProjectionHolder.hasGrant()) {
                onResult(true)
                return
            }
            onResultCallback = onResult
            val intent = Intent(context, AutoClickProjectionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
