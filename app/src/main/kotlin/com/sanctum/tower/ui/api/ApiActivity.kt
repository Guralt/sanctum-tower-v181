package com.sanctum.tower.ui.api

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageManager.NameNotFoundException
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.R
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailApi
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.*
import com.sanctum.tower.work.HWork.setAutoFreeze

class ApiActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            if (handleAction(intent.action)) finish()
        }.onFailure(::setErrorDialog)
    }

    private fun handleAction(action: String?): Boolean {
        if (action == Intent.ACTION_SHOW_APP_INFO) {
            setContent { AppTheme { RedirectBottomSheet(requirePackage) } }
            return false
        }

        val isDeepLink = action == Intent.ACTION_VIEW
        val resolvedAction = if (isDeepLink) {
            resolveSchemaAction(intent.data)
        } else {
            action ?: throw IllegalArgumentException("Unknown action:\nnull")
        }

        // Validate parameters before showing confirmation or executing.
        validateActionArguments(resolvedAction)

        val trusted = !isDeepLink && isTrustedInternalCaller()
        val requiresConfirmation = when {
            isDeepLink && resolvedAction != HailApi.ACTION_LAUNCH -> true
            !trusted && isPrivilegedOrDestructiveAction(resolvedAction) -> true
            else -> false
        }

        if (requiresConfirmation) {
            val actionLabel = describeAction(resolvedAction)
            val callerLabel = describeCaller(isDeepLink)
            setContent {
                AppTheme {
                    ConfirmActionDialog(
                        actionLabel = actionLabel,
                        callerLabel = callerLabel,
                        onConfirm = {
                            runCatching {
                                executeVerifiedAction(resolvedAction)
                                finish()
                            }.onFailure(::setErrorDialog)
                        }
                    )
                }
            }
            return false
        }

        executeVerifiedAction(resolvedAction)
        return true
    }

    private fun resolveSchemaAction(uri: Uri?): String {
        if (uri?.scheme != "sanctum") throw IllegalArgumentException("Unknown scheme:\n${uri?.scheme}")
        return when (uri.host) {
            "launch" -> HailApi.ACTION_LAUNCH
            "freeze" -> HailApi.ACTION_FREEZE
            "unfreeze" -> HailApi.ACTION_UNFREEZE
            "freeze_tag" -> HailApi.ACTION_FREEZE_TAG
            "unfreeze_tag" -> HailApi.ACTION_UNFREEZE_TAG
            "freeze_all" -> HailApi.ACTION_FREEZE_ALL
            "unfreeze_all" -> HailApi.ACTION_UNFREEZE_ALL
            "freeze_non_whitelisted" -> HailApi.ACTION_FREEZE_NON_WHITELISTED
            "freeze_auto" -> HailApi.ACTION_FREEZE_AUTO
            "lock" -> HailApi.ACTION_LOCK
            "lock_freeze" -> HailApi.ACTION_LOCK_FREEZE
            else -> throw IllegalArgumentException("Unknown host:\n${uri.host}")
        }
    }

    private fun validateActionArguments(resolvedAction: String) {
        when (resolvedAction) {
            HailApi.ACTION_LAUNCH -> {
                requirePackage
                runCatching { requireTagId }
            }
            HailApi.ACTION_FREEZE, HailApi.ACTION_UNFREEZE -> requirePackage
            HailApi.ACTION_FREEZE_TAG, HailApi.ACTION_UNFREEZE_TAG -> requireTagId
            HailApi.ACTION_FREEZE_ALL,
            HailApi.ACTION_UNFREEZE_ALL,
            HailApi.ACTION_FREEZE_NON_WHITELISTED,
            HailApi.ACTION_FREEZE_AUTO,
            HailApi.ACTION_LOCK,
            HailApi.ACTION_LOCK_FREEZE -> Unit
            else -> throw IllegalArgumentException("Unknown action:\n$resolvedAction")
        }
    }

    private fun executeVerifiedAction(resolvedAction: String) {
        when (resolvedAction) {
            HailApi.ACTION_LAUNCH -> launchApp(requirePackage, runCatching { requireTagId }.getOrNull())
            HailApi.ACTION_FREEZE -> setAppFrozen(requirePackage, true)
            HailApi.ACTION_UNFREEZE -> setAppFrozen(requirePackage, false)
            HailApi.ACTION_FREEZE_TAG -> setListFrozen(
                true, HailData.checkedList.filter { requireTagId in it.tagIdList }, true
            )
            HailApi.ACTION_UNFREEZE_TAG -> setListFrozen(
                false, HailData.checkedList.filter { requireTagId in it.tagIdList }
            )
            HailApi.ACTION_FREEZE_ALL -> setListFrozen(true)
            HailApi.ACTION_UNFREEZE_ALL -> setListFrozen(false)
            HailApi.ACTION_FREEZE_NON_WHITELISTED -> setListFrozen(true, skipWhitelisted = true)
            HailApi.ACTION_FREEZE_AUTO -> setAutoFreeze(false)
            HailApi.ACTION_LOCK -> lockScreen(false)
            HailApi.ACTION_LOCK_FREEZE -> lockScreen(true)
            else -> throw IllegalArgumentException("Unknown action:\n$resolvedAction")
        }
    }

    private fun isTrustedInternalCaller(): Boolean {
        val callerPkg = callingPackage ?: callingActivity?.packageName
        if (callerPkg == packageName) return true
        if (!callerPkg.isNullOrBlank()) {
            @Suppress("DEPRECATION")
            val sigMatch = runCatching {
                packageManager.checkSignatures(packageName, callerPkg) == PackageManager.SIGNATURE_MATCH
            }.getOrDefault(false)
            if (sigMatch) return true
        }
        val candidateToken = intent.getStringExtra(HailApi.EXTRA_API_TOKEN)
        return HailApi.verifyToken(this, candidateToken)
    }

    private fun isPrivilegedOrDestructiveAction(action: String): Boolean = when (action) {
        HailApi.ACTION_FREEZE,
        HailApi.ACTION_FREEZE_TAG,
        HailApi.ACTION_UNFREEZE_TAG,
        HailApi.ACTION_FREEZE_ALL,
        HailApi.ACTION_UNFREEZE_ALL,
        HailApi.ACTION_FREEZE_NON_WHITELISTED,
        HailApi.ACTION_FREEZE_AUTO,
        HailApi.ACTION_LOCK,
        HailApi.ACTION_LOCK_FREEZE -> true
        else -> false
    }

    private fun describeAction(action: String): String = when (action) {
        HailApi.ACTION_FREEZE -> {
            val pkg = runCatching { requirePackage }.getOrNull().orEmpty()
            "${getString(R.string.action_freeze)} ($pkg)"
        }
        HailApi.ACTION_UNFREEZE -> {
            val pkg = runCatching { requirePackage }.getOrNull().orEmpty()
            "${getString(R.string.action_unfreeze)} ($pkg)"
        }
        HailApi.ACTION_FREEZE_TAG -> {
            val tag = intent.run {
                if (this.action == Intent.ACTION_VIEW) data?.getQueryParameter(HailData.KEY_TAG)
                else getStringExtra(HailData.KEY_TAG)
            }.orEmpty()
            "${getString(R.string.action_freeze_tag)} ($tag)"
        }
        HailApi.ACTION_UNFREEZE_TAG -> {
            val tag = intent.run {
                if (this.action == Intent.ACTION_VIEW) data?.getQueryParameter(HailData.KEY_TAG)
                else getStringExtra(HailData.KEY_TAG)
            }.orEmpty()
            "${getString(R.string.action_unfreeze_tag)} ($tag)"
        }
        HailApi.ACTION_FREEZE_ALL -> getString(R.string.action_freeze_all)
        HailApi.ACTION_UNFREEZE_ALL -> getString(R.string.action_unfreeze_all)
        HailApi.ACTION_FREEZE_NON_WHITELISTED -> getString(R.string.action_freeze_non_whitelisted)
        HailApi.ACTION_FREEZE_AUTO -> getString(R.string.auto_freeze)
        HailApi.ACTION_LOCK -> getString(R.string.action_lock)
        HailApi.ACTION_LOCK_FREEZE -> getString(R.string.action_lock_freeze)
        else -> action
    }

    private fun describeCaller(isDeepLink: Boolean): String {
        val callerPkg = callingPackage ?: callingActivity?.packageName ?: referrer?.host
        return when {
            isDeepLink && !callerPkg.isNullOrBlank() ->
                "$callerPkg (${intent.data?.toString() ?: "sanctum://"})"
            isDeepLink ->
                getString(R.string.api_caller_deep_link, intent.data?.toString() ?: "sanctum://")
            !callerPkg.isNullOrBlank() -> callerPkg
            else -> getString(R.string.api_caller_external)
        }
    }

    private fun setErrorDialog(t: Throwable) = setContent { AppTheme { ErrorDialog(t) } }

    @Composable
    private fun ConfirmActionDialog(
        actionLabel: String,
        callerLabel: String,
        onConfirm: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        AlertDialog(
            containerColor = colors.glassDialog,
            tonalElevation = 0.dp,
            modifier = Modifier.border(BorderStroke(1.dp, colors.glassBorderStrong), RoundedCornerShape(24.dp)),
            title = {
                Text(
                    text = stringResource(R.string.api_confirm_title),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.api_confirm_message, actionLabel, callerLabel),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            onDismissRequest = ::finish,
            dismissButton = {
                Button(
                    onClick = ::finish,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    )
                ) {
                    Text(text = stringResource(android.R.string.cancel), fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirm) {
                    Text(
                        text = stringResource(R.string.action_continue),
                        color = colors.danger
                    )
                }
            }
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun RedirectBottomSheet(pkg: String) {
        val colors = SanctumTheme.colors
        ModalBottomSheet(
            onDismissRequest = ::finish,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.glassDialog,
            tonalElevation = 0.dp,
            scrimColor = colors.scrim,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(vertical = 12.dp)
                        .size(width = 40.dp, height = 4.dp)
                        .background(colors.accent.copy(alpha = 0.55f), RoundedCornerShape(2.dp))
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
                    .border(
                        width = 1.dp,
                        color = colors.glassBorderStrong.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(16.dp)
                    )
            ) {
                Text(
                    text = HPackages.getApplicationInfoOrNull(pkg)?.loadLabel(packageManager)?.toString() ?: pkg,
                    modifier = Modifier.padding(
                        horizontal = dimensionResource(R.dimen.padding_medium),
                        vertical = dimensionResource(R.dimen.padding_small)
                    ),
                    style = MaterialTheme.typography.headlineSmall
                )
                ClickableItem(
                    icon = Icons.AutoMirrored.Outlined.Launch, title = R.string.action_launch
                ) { launchApp(pkg) }
                ClickableItem(
                    icon = Icons.Rounded.AcUnit, title = R.string.action_freeze
                ) {
                    if (!HailData.isChecked(pkg)) HailData.addCheckedApp(pkg)
                    setAppFrozen(pkg, true)
                }
                ClickableItem(
                    icon = Icons.Rounded.BrightnessLow, title = R.string.action_unfreeze
                ) { setAppFrozen(pkg, false) }
            }
        }
    }

    @Composable
    private fun ClickableItem(icon: ImageVector, @StringRes title: Int, onClick: () -> Unit) = Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = {
            runCatching {
                onClick()
                finish()
            }.onFailure(::setErrorDialog)
        }), verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SanctumTheme.colors.accent,
            modifier = Modifier.padding(dimensionResource(R.dimen.padding_medium))
        )
        Text(text = stringResource(title), style = MaterialTheme.typography.bodyLarge)
    }

    @Composable
    private fun ErrorDialog(t: Throwable) {
        val colors = SanctumTheme.colors
        AlertDialog(
            containerColor = colors.glassDialog,
            tonalElevation = 0.dp,
            modifier = Modifier.border(BorderStroke(1.dp, colors.glassBorderStrong), RoundedCornerShape(24.dp)),
            text = { Text(text = t.message ?: t.stackTraceToString()) },
            onDismissRequest = ::finish,
            confirmButton = {
                TextButton(onClick = ::finish) {
                    Text(text = stringResource(android.R.string.ok))
                }
            })
    }

    private val requirePackage: String
        get() = intent.run {
            if (action == Intent.ACTION_VIEW) data?.getQueryParameter(HailData.KEY_PACKAGE)
            else getStringExtra(
                if (action != Intent.ACTION_SHOW_APP_INFO) HailData.KEY_PACKAGE
                else if (HTarget.N) Intent.EXTRA_PACKAGE_NAME
                else "android.intent.extra.PACKAGE_NAME"
            )
        }?.also {
            HPackages.getApplicationInfoOrNull(it) ?: throw NameNotFoundException(getString(R.string.app_not_installed))
        } ?: throw IllegalArgumentException("Package must not be null")

    private val requireTagId: Int
        get() = intent.run {
            if (action == Intent.ACTION_VIEW) data?.getQueryParameter(HailData.KEY_TAG)
            else getStringExtra(HailData.KEY_TAG)
        }?.let {
            HailData.tags.find { tag -> tag.first == it }?.second
                ?: throw IllegalStateException("Tag unavailable:\n$it")
        } ?: throw IllegalArgumentException("Tag must not be null")

    private fun launchApp(pkg: String, tagId: Int? = null) {
        if (tagId != null) setListFrozen(false, HailData.checkedList.filter { tagId in it.tagIdList })
        if (AppManager.isAppFrozen(pkg) && AppManager.setAppFrozen(pkg, false)) {
            app.setAutoFreezeService()
        }
        if (HailData.workingMode == HailData.MODE_ISLAND_HIDE) {
            HIsland.ensureLaunchIntentExists(packageName)
        }
        packageManager.getLaunchIntentForPackage(pkg)?.let {
            HShortcuts.addDynamicShortcut(pkg)
            startActivity(it)
        } ?: throw ActivityNotFoundException(getString(R.string.activity_not_found))
    }

    private fun setAppFrozen(pkg: String, frozen: Boolean) = when {
        frozen && !HailData.isChecked(pkg) -> throw SecurityException("Package not checked")
        AppManager.isAppFrozen(pkg) != frozen && !AppManager.setAppFrozen(
            pkg, frozen
        ) -> throw IllegalStateException(getString(R.string.permission_denied))

        else -> {
            HUI.showToast(
                if (frozen) R.string.msg_freeze else R.string.msg_unfreeze,
                HPackages.getApplicationInfoOrNull(pkg)?.loadLabel(packageManager) ?: pkg
            )
            app.setAutoFreezeService()
        }
    }

    private fun setListFrozen(
        frozen: Boolean, list: List<AppInfo> = HailData.checkedList, skipWhitelisted: Boolean = false
    ) {
        val filtered =
            list.filter { AppManager.isAppFrozen(it.packageName) != frozen && !(skipWhitelisted && HailData.isWhitelisted(it.packageName)) }
        when (val result = AppManager.setListFrozen(frozen, *filtered.toTypedArray())) {
            null -> throw IllegalStateException(getString(R.string.permission_denied))
            else -> {
                HUI.showToast(
                    if (frozen) R.string.msg_freeze else R.string.msg_unfreeze, result
                )
                app.setAutoFreezeService()
            }
        }
    }

    private fun lockScreen(freezeAll: Boolean) {
        if (freezeAll) setListFrozen(true)
        if (AppManager.lockScreen.not()) throw IllegalStateException(getString(R.string.permission_denied))
    }
}