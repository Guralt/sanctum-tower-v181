package com.sanctum.tower.shizuku

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sanctum.tower.R
import com.sanctum.tower.shizuku.server.ClientPermissionStore
import com.sanctum.tower.shizuku.server.SanctumShizukuService
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants

/**
 * Translucent Blue Archive Night glass confirmation dialog for third-party Shizuku clients
 * requesting access to Sanctum Tower's embedded Shizuku server.
 */
class RequestPermissionActivity : AppCompatActivity() {

    private var requestUid: Int = -1
    private var requestPid: Int = -1
    private var requestPackageName: String = ""
    private var requestCode: Int = 0
    private var resolvedLabel: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestUid = intent.getIntExtra(SanctumShizukuService.EXTRA_REQUEST_UID, -1)
        requestPid = intent.getIntExtra(SanctumShizukuService.EXTRA_REQUEST_PID, -1)
        requestPackageName = intent.getStringExtra(SanctumShizukuService.EXTRA_REQUEST_PACKAGE).orEmpty()
        requestCode = intent.getIntExtra(SanctumShizukuService.EXTRA_REQUEST_CODE, 0)

        if (requestPackageName.isBlank() && requestUid > 0) {
            requestPackageName = packageManager.getPackagesForUid(requestUid)?.firstOrNull().orEmpty()
        }

        resolvedLabel = runCatching {
            val info = packageManager.getApplicationInfo(requestPackageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrElse {
            requestPackageName.ifBlank { "UID $requestUid" }
        }

        setContent {
            AppTheme(darkTheme = true) {
                PermissionPromptDialog(
                    appLabel = resolvedLabel,
                    packageName = requestPackageName,
                    uid = requestUid,
                    onAllowAlways = { dispatchResult(true) },
                    onDeny = { dispatchResult(false) }
                )
            }
        }
    }

    private fun dispatchResult(allowed: Boolean) {
        if (requestPackageName.isNotBlank()) {
            val state = if (allowed) {
                ClientPermissionStore.STATE_ALLOWED
            } else {
                ClientPermissionStore.STATE_DENIED
            }
            ClientPermissionStore.getInstance(this)
                .setPermissionState(requestPackageName, requestUid, state)
        }
        val reply = Bundle().apply {
            putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
        }
        runCatching {
            if (Shizuku.pingBinder()) {
                Shizuku.dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, reply)
            }
        }
        setResult(if (allowed) RESULT_OK else RESULT_CANCELED)
        SanctumShizukuManager.refreshNow(this)
        finish()
    }
}

@Composable
private fun PermissionPromptDialog(
    appLabel: String,
    packageName: String,
    uid: Int,
    onAllowAlways: () -> Unit,
    onDeny: () -> Unit
) {
    val colors = SanctumTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = colors.glassDialog,
            border = BorderStroke(1.dp, colors.glassBorderStrong)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Security,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.shizuku_3p_prompt_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.shizuku_3p_prompt_body, appLabel),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "$packageName • UID $uid",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.accent
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)
                ) {
                    OutlinedButton(
                        onClick = onDeny,
                        border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.65f))
                    ) {
                        Text(
                            text = stringResource(R.string.shizuku_3p_deny),
                            color = colors.dangerText,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Button(
                        onClick = onAllowAlways,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.shizuku_3p_allow_always),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
