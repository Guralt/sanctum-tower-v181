package com.sanctum.tower.ui.details

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.Signature
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rosan.dhizuku.api.Dhizuku
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.HailApp
import com.sanctum.tower.R
import com.sanctum.tower.apk.ApkBackup
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.DirtyDataUpdater
import com.sanctum.tower.app.HailData
import com.sanctum.tower.permission.AppOpEntry
import com.sanctum.tower.permission.AppOpMode
import com.sanctum.tower.permission.AppOpsCompat
import com.sanctum.tower.permission.PermissionManager
import com.sanctum.tower.rules.ComponentRule
import com.sanctum.tower.rules.PackageRulesSnapshot
import com.sanctum.tower.rules.RulesController
import com.sanctum.tower.scanner.ApkScanner
import com.sanctum.tower.scanner.ApkSignatureSchemeScanner
import com.sanctum.tower.scanner.ApkSignatureSchemes
import com.sanctum.tower.scanner.TrackerDatabase
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.usage.AppUsageStatsManager
import com.sanctum.tower.usage.TimeInterval
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HPolicy
import com.sanctum.tower.utils.HShell
import com.sanctum.tower.utils.HShizuku
import com.sanctum.tower.utils.HTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Locale

class AppDetailsViewModel : ViewModel() {

    private val _state = MutableLiveData<AppDetailsState>(AppDetailsState.Loading)
    val state: LiveData<AppDetailsState> = _state

    private val _scanState = MutableLiveData<TrackerScanState>(TrackerScanState.Idle)
    val scanState: LiveData<TrackerScanState> = _scanState

    private val _permissionOpsState = MutableLiveData<PermissionOpsState>(PermissionOpsState.Loading)
    val permissionOpsState: LiveData<PermissionOpsState> = _permissionOpsState

    private val _rulesState = MutableLiveData(ComponentRulesState())
    val rulesState: LiveData<ComponentRulesState> = _rulesState

    private val _usageState = MutableLiveData<AppUsageState>(AppUsageState.Loading)
    val usageState: LiveData<AppUsageState> = _usageState

    private var currentPackageName: String? = null
    private var scannedPackageName: String? = null
    private var scanJob: Job? = null
    private var permOpsJob: Job? = null
    private var usageJob: Job? = null
    private var usageInterval: TimeInterval.IntervalType = TimeInterval.IntervalType.DAILY

    fun loadAppDetails(context: Context, packageName: String) {
        val packageChanged = currentPackageName != packageName
        currentPackageName = packageName
        _state.value = AppDetailsState.Loading
        permOpsJob?.cancel()
        usageJob?.cancel()
        _permissionOpsState.value = PermissionOpsState.Loading
        _usageState.value = AppUsageState.Loading
        _rulesState.value = ComponentRulesState(
            privilege = RulesController.resolvePrivilege(),
            rules = emptyList(),
            isMutating = false,
            isSelfPackage = packageName == BuildConfig.APPLICATION_ID
        )
        if (packageChanged) {
            scanJob?.cancel()
            scannedPackageName = null
            _scanState.value = TrackerScanState.Scanning
        }

        val appContext = context.applicationContext
        viewModelScope.launch {
            val (result, rulesResult) = withContext(Dispatchers.IO) {
                fetchDetailsWithRules(appContext, packageName)
            }
            _state.value = result
            _rulesState.value = rulesResult
            if (result is AppDetailsState.Success) {
                loadPermissionOps(appContext, packageName)
                loadPackageUsage(appContext, packageName, usageInterval)
                if (scannedPackageName != packageName) {
                    val appInfo = HPackages.getApplicationInfoOrNull(packageName)
                    if (appInfo != null) {
                        val compNames = buildList {
                            result.data.activities.forEach { add(it.name) }
                            result.data.receivers.forEach { add(it.name) }
                            result.data.services.forEach { add(it.name) }
                            result.data.providers.forEach { add(it.name) }
                        }
                        startOfflineScan(appContext, packageName, appInfo, compNames)
                    } else {
                        _scanState.value = TrackerScanState.Ready(
                            com.sanctum.tower.scanner.ApkScanReport(
                                trackers = emptyList(),
                                nativeLibraries = emptyList(),
                                architectures = emptyList(),
                                dexFilesScanned = 0,
                                apksScanned = 0
                            )
                        )
                    }
                }
            }
        }
    }

    fun setUsageInterval(context: Context, intervalType: TimeInterval.IntervalType) {
        val pkg = currentPackageName ?: return
        if (usageInterval == intervalType && _usageState.value is AppUsageState.Ready) return
        usageInterval = intervalType
        loadPackageUsage(context.applicationContext, pkg, intervalType)
    }

    fun refreshUsageIfPermissionChanged(context: Context) {
        val pkg = currentPackageName ?: return
        val ready = _usageState.value as? AppUsageState.Ready ?: return
        val grantedNow = AppUsageStatsManager.hasUsageAccess(context.applicationContext)
        if (grantedNow != ready.hasUsageAccess) {
            loadPackageUsage(context.applicationContext, pkg, usageInterval)
        }
    }

    private fun loadPackageUsage(
        context: Context,
        packageName: String,
        intervalType: TimeInterval.IntervalType
    ) {
        usageJob?.cancel()
        usageJob = viewModelScope.launch {
            val ready = withContext(Dispatchers.IO) {
                val appInfo = HPackages.getApplicationInfoOrNull(packageName)
                val pm = context.packageManager
                val granted = AppUsageStatsManager.hasUsageAccess(context)
                if (appInfo == null) {
                    AppUsageState.Ready(
                        intervalType = intervalType,
                        hasUsageAccess = granted,
                        info = com.sanctum.tower.usage.PackageUsageInfo(
                            packageName,
                            packageName,
                            -1,
                            false,
                            0L,
                            0L,
                            0,
                            null
                        )
                    )
                } else {
                    val label = runCatching { AppIconCache.getLabel(appInfo, pm) }
                        .getOrDefault(packageName)
                    val info = AppUsageStatsManager.getInstance().queryPackageUsage(
                        context,
                        appInfo,
                        label,
                        TimeInterval.forType(intervalType)
                    )
                    AppUsageState.Ready(
                        intervalType = intervalType,
                        hasUsageAccess = granted,
                        info = info
                    )
                }
            }
            _usageState.value = ready
        }
    }

    private fun loadPermissionOps(context: Context, packageName: String) {
        permOpsJob?.cancel()
        permOpsJob = viewModelScope.launch {
            val ready = withContext(Dispatchers.IO) {
                val privilege = PermissionManager.resolvePrivilegeStatus()
                val appOps = PermissionManager.loadAppOps(context, packageName, privilege)
                PermissionOpsState.Ready(privilege = privilege, appOps = appOps)
            }
            _permissionOpsState.value = ready
        }
    }

    fun toggleUsesPermission(
        context: Context,
        entry: PermissionEntry,
        targetGranted: Boolean,
        onComplete: (success: Boolean) -> Unit
    ) {
        val pkg = currentPackageName
        val currentPermState = _permissionOpsState.value as? PermissionOpsState.Ready
        if (pkg == null || currentPermState == null || currentPermState.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _permissionOpsState.value = currentPermState.copy(isMutating = true)
        viewModelScope.launch {
            val (success, updatedDetails, updatedOps) = withContext(Dispatchers.IO) {
                val privilege = PermissionManager.resolvePrivilegeStatus()
                when {
                    entry.isAppOpBacked && privilege.canToggleAppOps -> {
                        val opEntry = PermissionManager.resolveAppOpForPermission(
                            opCode = entry.appOpCode,
                            permissionName = entry.name,
                            loadedOps = currentPermState.appOps
                        )
                        val targetMode = if (targetGranted) AppOpMode.ALLOWED else AppOpMode.IGNORED
                        val ok = PermissionManager.setAppOpMode(privilege, pkg, opEntry, targetMode)
                        val ops = PermissionManager.loadAppOps(appContext, pkg, privilege).let { list ->
                            if (ok) list.map { if (it.opCode == opEntry.opCode) it.copy(mode = targetMode) else it }
                            else list
                        }
                        Triple(ok, null, PermissionOpsState.Ready(privilege = privilege, appOps = ops, isMutating = false))
                    }

                    entry.isRuntime && privilege.canTogglePermissions -> {
                        val ok = PermissionManager.setRuntimePermission(privilege, pkg, entry.name, targetGranted)
                        val details = if (ok) fetchDetails(appContext, pkg) else null
                        val ops = PermissionManager.loadAppOps(appContext, pkg, privilege)
                        Triple(ok, details, PermissionOpsState.Ready(privilege = privilege, appOps = ops, isMutating = false))
                    }

                    else -> {
                        Triple(false, null, currentPermState.copy(isMutating = false))
                    }
                }
            }
            if (updatedDetails != null) {
                _state.value = updatedDetails
            }
            if (success) {
                AppsViewModel.markStateDirty()
            }
            _permissionOpsState.value = updatedOps
            onComplete(success)
        }
    }

    fun setAppOpMode(
        context: Context,
        entry: AppOpEntry,
        targetMode: AppOpMode,
        onComplete: (success: Boolean) -> Unit
    ) {
        val pkg = currentPackageName
        val currentPermState = _permissionOpsState.value as? PermissionOpsState.Ready
        if (pkg == null || currentPermState == null || currentPermState.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _permissionOpsState.value = currentPermState.copy(isMutating = true)
        viewModelScope.launch {
            val (success, updatedOps) = withContext(Dispatchers.IO) {
                val privilege = PermissionManager.resolvePrivilegeStatus()
                val ok = PermissionManager.setAppOpMode(privilege, pkg, entry, targetMode)
                val targetSwitch = AppOpsCompat.opToSwitch(entry.opCode).let {
                    if (it >= 0) it else entry.opCode
                }
                val ops = PermissionManager.loadAppOps(appContext, pkg, privilege).let { list ->
                    if (ok) list.map {
                        val opSwitch = it.switchOpCode ?: AppOpsCompat.opToSwitch(it.opCode).let { s ->
                            if (s >= 0) s else it.opCode
                        }
                        if (it.opCode == targetSwitch || opSwitch == targetSwitch) it.copy(mode = targetMode)
                        else it
                    }
                    else list
                }
                ok to PermissionOpsState.Ready(privilege = privilege, appOps = ops, isMutating = false)
            }
            if (success) {
                AppsViewModel.markStateDirty()
            }
            _permissionOpsState.value = updatedOps
            onComplete(success)
        }
    }

    fun setComponentRule(
        context: Context,
        componentName: String,
        type: ComponentRule.Type,
        pendingOrTargetStatus: String,
        onComplete: (success: Boolean) -> Unit
    ) {
        val pkg = currentPackageName
        val currentRules = _rulesState.value ?: ComponentRulesState()
        if (pkg == null || pkg == BuildConfig.APPLICATION_ID || currentRules.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _rulesState.value = currentRules.copy(isMutating = true)
        viewModelScope.launch {
            val (ok, refreshed) = withContext(Dispatchers.IO) {
                val applied = RulesController.applyComponentStatus(
                    appContext,
                    pkg,
                    componentName,
                    type,
                    pendingOrTargetStatus
                )
                applied to fetchDetailsWithRules(appContext, pkg)
            }
            val (updatedDetails, updatedRules) = refreshed
            _state.value = updatedDetails
            _rulesState.value = updatedRules
            onComplete(ok)
        }
    }

    fun deleteComponentRule(
        context: Context,
        componentName: String,
        type: ComponentRule.Type,
        onComplete: (success: Boolean) -> Unit
    ) {
        val pkg = currentPackageName
        val currentRules = _rulesState.value ?: ComponentRulesState()
        if (pkg == null || pkg == BuildConfig.APPLICATION_ID || currentRules.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _rulesState.value = currentRules.copy(isMutating = true)
        viewModelScope.launch {
            val (ok, refreshed) = withContext(Dispatchers.IO) {
                val deleted = RulesController.deleteSingleRule(
                    appContext,
                    pkg,
                    componentName,
                    type
                )
                deleted to fetchDetailsWithRules(appContext, pkg)
            }
            val (updatedDetails, updatedRules) = refreshed
            _state.value = updatedDetails
            _rulesState.value = updatedRules
            onComplete(ok)
        }
    }

    fun reapplyPackageRules(
        context: Context,
        onComplete: (success: Boolean) -> Unit
    ) {
        val pkg = currentPackageName
        val currentRules = _rulesState.value ?: ComponentRulesState()
        if (pkg == null || pkg == BuildConfig.APPLICATION_ID || currentRules.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _rulesState.value = currentRules.copy(isMutating = true)
        viewModelScope.launch {
            val (ok, refreshed) = withContext(Dispatchers.IO) {
                val applied = RulesController.reapplyPackageRules(appContext, pkg)
                applied to fetchDetailsWithRules(appContext, pkg)
            }
            val (updatedDetails, updatedRules) = refreshed
            _state.value = updatedDetails
            _rulesState.value = updatedRules
            onComplete(ok)
        }
    }

    fun resetAllComponents(
        context: Context,
        onComplete: (success: Boolean) -> Unit
    ) {
        val pkg = currentPackageName
        val currentRules = _rulesState.value ?: ComponentRulesState()
        if (pkg == null || pkg == BuildConfig.APPLICATION_ID || currentRules.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _rulesState.value = currentRules.copy(isMutating = true)
        viewModelScope.launch {
            val (ok, refreshed) = withContext(Dispatchers.IO) {
                val reset = RulesController.resetAllComponents(appContext, pkg)
                reset to fetchDetailsWithRules(appContext, pkg)
            }
            val (updatedDetails, updatedRules) = refreshed
            _state.value = updatedDetails
            _rulesState.value = updatedRules
            onComplete(ok)
        }
    }

    private fun startOfflineScan(
        context: Context,
        packageName: String,
        appInfo: ApplicationInfo,
        manifestComponents: List<String> = emptyList()
    ) {
        scanJob?.cancel()
        _scanState.value = TrackerScanState.Scanning
        scanJob = viewModelScope.launch {
            val report = ApkScanner.scanApplication(context, appInfo, manifestComponents)
            scannedPackageName = packageName
            _scanState.value = TrackerScanState.Ready(report)
        }
    }

    fun toggleFreeze(context: Context, onComplete: (success: Boolean) -> Unit) {
        val pkg = currentPackageName
        if (pkg == null) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                val currentlyFrozen = AppManager.isAppFrozen(pkg)
                AppManager.setAppFrozen(pkg, !currentlyFrozen)
            }
            if (success) {
                AppsViewModel.invalidateCache(clearLabels = false)
                val (updated, updatedRules) = withContext(Dispatchers.IO) {
                    fetchDetailsWithRules(appContext, pkg)
                }
                _state.value = updated
                _rulesState.value = updatedRules
            }
            onComplete(success)
        }
    }

    fun uninstallApp(context: Context, onComplete: (UninstallOutcome) -> Unit) {
        val pkg = currentPackageName
        val header = (_state.value as? AppDetailsState.Success)?.data?.header
        if (pkg == null || pkg == BuildConfig.APPLICATION_ID || header == null || !header.canUninstall) {
            onComplete(UninstallOutcome.FAILED)
            return
        }
        val appContext = context.applicationContext
        val usesFallback = header.usesSystemDeleteFallback
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val uninstalled = AppManager.uninstallApp(pkg)
                when {
                    uninstalled -> {
                        DirtyDataUpdater.update(appContext)
                        AppsViewModel.invalidateCache()
                        UninstallOutcome.SUCCESS
                    }

                    usesFallback -> UninstallOutcome.SYSTEM_DIALOG_LAUNCHED

                    else -> UninstallOutcome.FAILED
                }
            }
            onComplete(outcome)
        }
    }

    fun refreshUninstallCapability(context: Context) {
        val pkg = currentPackageName ?: return
        val currentState = _state.value as? AppDetailsState.Success ?: return
        val appContext = context.applicationContext
        viewModelScope.launch {
            val appInfo = withContext(Dispatchers.IO) {
                HPackages.getApplicationInfoOrNull(pkg)
            }
            if (appInfo == null) {
                if (currentPackageName == pkg) {
                    _state.value = AppDetailsState.Error(appContext.getString(R.string.app_not_installed))
                }
                return@launch
            }
            if (currentPackageName != pkg) return@launch
            val currentHeader = currentState.data.header
            val uninstalledNow = HPackages.isAppUninstalled(appInfo)
            if (uninstalledNow != currentHeader.isUninstalled) {
                loadAppDetails(appContext, pkg)
                return@launch
            }

            val permReady = _permissionOpsState.value as? PermissionOpsState.Ready
            val rulesSnapshotState = _rulesState.value
            val (latestPermPrivilege, latestRulesPrivilege) = withContext(Dispatchers.IO) {
                PermissionManager.resolvePrivilegeStatus() to RulesController.resolvePrivilege()
            }
            if (currentPackageName != pkg) return@launch

            if (permReady != null && !permReady.isMutating && permReady.privilege != latestPermPrivilege) {
                loadPermissionOps(appContext, pkg)
            }

            if (rulesSnapshotState != null &&
                !rulesSnapshotState.isMutating &&
                rulesSnapshotState.privilege != latestRulesPrivilege
            ) {
                val (updatedState, updatedRules) = withContext(Dispatchers.IO) {
                    fetchDetailsWithRules(appContext, pkg)
                }
                if (currentPackageName == pkg) {
                    _state.value = updatedState
                    _rulesState.value = updatedRules
                }
                return@launch
            }

            val capability = withContext(Dispatchers.IO) {
                resolveActionCapability(appContext, pkg, appInfo)
            }
            if (currentPackageName != pkg) return@launch
            val latestState = _state.value as? AppDetailsState.Success ?: return@launch
            val latestHeader = latestState.data.header
            if (latestHeader.canUninstall != capability.canUninstall ||
                latestHeader.uninstallUnavailableReason != capability.uninstallUnavailableReason ||
                latestHeader.usesSystemDeleteFallback != capability.usesSystemDeleteFallback ||
                latestHeader.isUninstalled != capability.isUninstalled ||
                latestHeader.canReinstall != capability.canReinstall ||
                latestHeader.reinstallUnavailableReason != capability.reinstallUnavailableReason
            ) {
                _state.value = AppDetailsState.Success(
                    latestState.data.copy(
                        header = latestHeader.copy(
                            canUninstall = capability.canUninstall,
                            uninstallUnavailableReason = capability.uninstallUnavailableReason,
                            usesSystemDeleteFallback = capability.usesSystemDeleteFallback,
                            isUninstalled = capability.isUninstalled,
                            canReinstall = capability.canReinstall,
                            reinstallUnavailableReason = capability.reinstallUnavailableReason
                        )
                    )
                )
            }
        }
    }

    fun reinstallApp(context: Context, onComplete: (Boolean) -> Unit) {
        val pkg = currentPackageName
        val header = (_state.value as? AppDetailsState.Success)?.data?.header
        if (pkg == null || pkg == BuildConfig.APPLICATION_ID || header == null || !header.isUninstalled || !header.canReinstall) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                val ok = AppManager.reinstallApp(pkg)
                if (ok) {
                    DirtyDataUpdater.update(appContext)
                    AppsViewModel.invalidateCache()
                }
                ok
            }
            if (success) {
                val (updated, updatedRules) = withContext(Dispatchers.IO) {
                    fetchDetailsWithRules(appContext, pkg)
                }
                _state.value = updated
                _rulesState.value = updatedRules
            }
            onComplete(success)
        }
    }

    private data class ActionCapability(
        val isUninstalled: Boolean,
        val canUninstall: Boolean,
        val uninstallUnavailableReason: String?,
        val usesSystemDeleteFallback: Boolean,
        val canReinstall: Boolean,
        val reinstallUnavailableReason: String?
    )

    private fun resolveActionCapability(
        context: Context,
        packageName: String,
        appInfo: ApplicationInfo
    ): ActionCapability {
        val isUninstalled = HPackages.isAppUninstalled(appInfo)
        if (packageName == BuildConfig.APPLICATION_ID) {
            return ActionCapability(
                isUninstalled = isUninstalled,
                canUninstall = false,
                uninstallUnavailableReason = null,
                usesSystemDeleteFallback = false,
                canReinstall = false,
                reinstallUnavailableReason = null
            )
        }
        val mode = HailData.workingMode
        if (isUninstalled) {
            val (canReinstall, reinstallReason) = when {
                mode.startsWith(HailData.SU) || mode.startsWith(HailData.JAILBREAK) -> {
                    if (HShell.checkSU) true to null
                    else false to context.getString(R.string.uninstall_reason_root_required)
                }

                mode.startsWith(HailData.SHIZUKU) -> {
                    val reason = HShizuku.getUnavailableReason(context)
                    if (reason == null) true to null else false to reason
                }

                else -> false to context.getString(R.string.reinstall_reason_mode_required)
            }
            return ActionCapability(
                isUninstalled = true,
                canUninstall = false,
                uninstallUnavailableReason = context.getString(R.string.state_uninstalled),
                usesSystemDeleteFallback = false,
                canReinstall = canReinstall,
                reinstallUnavailableReason = reinstallReason
            )
        }
        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        val requiresSystemPrivileges = isSystem && !isUpdatedSystem
        val (canUninstall, uninstallReason, usesDeleteFallback) = when {
            mode.startsWith(HailData.SU) || mode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) Triple(true, null, false)
                else Triple(false, context.getString(R.string.uninstall_reason_root_required), false)
            }

            mode.startsWith(HailData.SHIZUKU) -> {
                val reason = HShizuku.getUnavailableReason(context)
                if (reason == null) Triple(true, null, false)
                else Triple(false, reason, false)
            }

            mode.startsWith(HailData.OWNER) -> {
                when {
                    requiresSystemPrivileges ->
                        Triple(false, context.getString(R.string.uninstall_reason_system_mode), false)
                    HPolicy.isDeviceOwnerActive -> Triple(true, null, false)
                    else -> Triple(false, context.getString(R.string.uninstall_reason_owner_required), false)
                }
            }

            mode.startsWith(HailData.DHIZUKU) -> {
                when {
                    requiresSystemPrivileges ->
                        Triple(false, context.getString(R.string.uninstall_reason_system_mode), false)
                    runCatching { Dhizuku.init(HailApp.app) && Dhizuku.isPermissionGranted() }.getOrDefault(false) ->
                        Triple(true, null, false)
                    else -> Triple(false, context.getString(R.string.uninstall_reason_dhizuku_required), false)
                }
            }

            else -> {
                if (requiresSystemPrivileges) {
                    Triple(false, context.getString(R.string.uninstall_reason_system_mode), false)
                } else {
                    Triple(true, null, true)
                }
            }
        }
        return ActionCapability(
            isUninstalled = false,
            canUninstall = canUninstall,
            uninstallUnavailableReason = uninstallReason,
            usesSystemDeleteFallback = usesDeleteFallback,
            canReinstall = false,
            reinstallUnavailableReason = null
        )
    }

    private fun fetchDetails(context: Context, packageName: String): AppDetailsState =
        fetchDetailsWithRules(context, packageName).first

    private fun fetchDetailsWithRules(
        context: Context,
        packageName: String
    ): Pair<AppDetailsState, ComponentRulesState> {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or
                PackageManager.GET_SERVICES or
                PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or
                PackageManager.GET_PERMISSIONS or
                PackageManager.GET_META_DATA or
                (if (HTarget.N) PackageManager.MATCH_UNINSTALLED_PACKAGES else 8192) or
                (if (HTarget.N) PackageManager.MATCH_DISABLED_COMPONENTS else @Suppress("DEPRECATION") PackageManager.GET_DISABLED_COMPONENTS) or
                (if (HTarget.P) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES)

        val packageInfo = runCatching {
            if (HTarget.T) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, flags)
            }
        }.getOrNull() ?: return AppDetailsState.Error(context.getString(R.string.app_not_installed)) to
            ComponentRulesState(
                privilege = RulesController.resolvePrivilege(),
                isSelfPackage = packageName == BuildConfig.APPLICATION_ID
            )

        val appInfo = packageInfo.applicationInfo ?: return AppDetailsState.Error(context.getString(R.string.app_not_installed)) to
            ComponentRulesState(
                privilege = RulesController.resolvePrivilege(),
                isSelfPackage = packageName == BuildConfig.APPLICATION_ID
            )

        val snapshot = RulesController.loadPackageState(context, packageName)
        val rulesByName = snapshot.rules.associateBy { it.name }

        // 1. App Header Info (reuse shared caches)
        val label = AppIconCache.getLabel(appInfo, pm)
        val icon = AppIconCache.getOrLoadDrawable(context, appInfo)
        val isUninstalled = HPackages.isAppUninstalled(appInfo)
        val isFrozen = AppManager.isAppFrozen(appInfo)
        val frozenDesc = when {
            isUninstalled -> context.getString(R.string.state_uninstalled)
            !isFrozen -> context.getString(R.string.status_unfrozen)
            HPackages.isAppDisabled(appInfo) -> context.getString(R.string.state_disabled)
            HPackages.isAppHidden(appInfo) -> context.getString(R.string.state_hidden)
            HPackages.isAppSuspended(appInfo) -> context.getString(R.string.state_suspended)
            HPackages.isAppStopped(appInfo) -> context.getString(R.string.state_running)
            else -> context.getString(R.string.status_frozen)
        }

        val versionCode: Long = if (HTarget.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }

        val minSdk = if (HTarget.N) appInfo.minSdkVersion else 23
        val targetSdk = appInfo.targetSdkVersion
        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val isLaunchable = pm.getLaunchIntentForPackage(packageName) != null
        val splitCount = ApkBackup.getSplitCount(appInfo)
        val isSelf = packageName == BuildConfig.APPLICATION_ID
        val capability = resolveActionCapability(context, packageName, appInfo)

        val header = AppHeaderInfo(
            packageName = packageName,
            label = label,
            versionName = packageInfo.versionName,
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            firstInstallTime = packageInfo.firstInstallTime,
            lastUpdateTime = packageInfo.lastUpdateTime,
            isFrozen = isFrozen,
            frozenModeDesc = frozenDesc,
            isSystemApp = isSystem,
            uid = appInfo.uid,
            sourceDir = appInfo.sourceDir ?: "",
            dataDir = appInfo.dataDir,
            icon = icon,
            isLaunchable = isLaunchable,
            splitCount = splitCount,
            isSelfPackage = isSelf,
            canUninstall = capability.canUninstall,
            uninstallUnavailableReason = capability.uninstallUnavailableReason,
            usesSystemDeleteFallback = capability.usesSystemDeleteFallback,
            isUninstalled = capability.isUninstalled,
            canReinstall = capability.canReinstall,
            reinstallUnavailableReason = capability.reinstallUnavailableReason
        )

        // 2. Components
        val activities = packageInfo.activities?.map {
            buildComponentEntry(context, pm, packageName, it.name, ComponentType.ACTIVITY, it.exported, it.enabled, it.permission, snapshot, rulesByName)
        }?.sortedBy { it.simpleName } ?: emptyList()

        val receivers = packageInfo.receivers?.map {
            buildComponentEntry(context, pm, packageName, it.name, ComponentType.RECEIVER, it.exported, it.enabled, it.permission, snapshot, rulesByName)
        }?.sortedBy { it.simpleName } ?: emptyList()

        val services = packageInfo.services?.map {
            buildComponentEntry(context, pm, packageName, it.name, ComponentType.SERVICE, it.exported, it.enabled, it.permission, snapshot, rulesByName)
        }?.sortedBy { it.simpleName } ?: emptyList()

        val providers = packageInfo.providers?.map {
            buildComponentEntry(
                context,
                pm,
                packageName,
                it.name,
                ComponentType.PROVIDER,
                it.exported,
                it.enabled,
                it.readPermission ?: it.writePermission,
                snapshot,
                rulesByName
            )
        }?.sortedBy { it.simpleName } ?: emptyList()

        // 3. Declared Permissions & Uses Permissions
        val declaredPermissions = extractDeclaredPermissions(pm, packageInfo)
        val permissions = extractPermissions(pm, packageInfo)

        // 4. Signatures / Certificates & Signature Schemes
        val signatureSchemes = ApkSignatureSchemeScanner.scan(header.sourceDir)
        val signatures = extractCertificates(context, packageInfo, signatureSchemes)

        // 5. Manifest Summary & Raw XML
        val manifestSummary = extractManifest(context, appInfo, packageInfo, activities.size, receivers.size, services.size, providers.size, permissions.size)

        val detailsData = AppDetailsData(
            header = header,
            activities = activities,
            receivers = receivers,
            services = services,
            providers = providers,
            declaredPermissions = declaredPermissions,
            permissions = permissions,
            signatures = signatures,
            signatureSchemes = signatureSchemes,
            manifestSummary = manifestSummary
        )

        val activeRuleEntries = snapshot.rules
            .filter { !it.isUnblocked }
            .map { rule ->
                ComponentRuleEntry(
                    packageName = rule.packageName,
                    componentName = rule.name,
                    simpleName = rule.name.substringAfterLast('.'),
                    type = rule.type,
                    ruleStatus = rule.ruleStatus,
                    isBlocked = rule.isBlocked,
                    isIfw = rule.isIfw,
                    isPmDisabled = rule.isPmDisabled,
                    isEnabledOverride = rule.isEnabledOverride
                )
            }
            .sortedWith(compareBy<ComponentRuleEntry>({ it.type.ordinal }, { it.simpleName.lowercase(Locale.ROOT) }))

        val rulesState = ComponentRulesState(
            privilege = snapshot.privilege,
            rules = activeRuleEntries,
            isMutating = false,
            isSelfPackage = packageName == BuildConfig.APPLICATION_ID
        )

        return AppDetailsState.Success(detailsData) to rulesState
    }

    private fun buildComponentEntry(
        context: Context,
        pm: PackageManager,
        packageName: String,
        className: String,
        type: ComponentType,
        exported: Boolean,
        manifestEnabled: Boolean,
        permission: String?,
        snapshot: PackageRulesSnapshot,
        rulesByName: Map<String, ComponentRule>
    ): ComponentEntry {
        val pmState = runCatching {
            pm.getComponentEnabledSetting(ComponentName(packageName, className))
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val isPmDisabled = pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        val isForcedEnabled = pmState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val enabled = when (pmState) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
            else -> manifestEnabled
        }
        val rule = rulesByName[className]
        val isIfwBlocked = type != ComponentType.PROVIDER && (
            if (snapshot.privilege.canUseIfw) {
                snapshot.ifwComponents.containsKey(className)
            } else {
                rule?.isIfw == true && rule.isBlocked
            }
            )
        val isTracker = TrackerDatabase.isTrackerComponent(context, className)
        return ComponentEntry(
            name = className,
            simpleName = className.substringAfterLast('.'),
            type = type,
            exported = exported,
            enabled = enabled,
            permission = permission,
            isPmDisabled = isPmDisabled,
            isIfwBlocked = isIfwBlocked,
            isForcedEnabled = isForcedEnabled,
            ruleStatus = rule?.ruleStatus,
            isTracker = isTracker
        )
    }

    private fun extractDeclaredPermissions(pm: PackageManager, packageInfo: PackageInfo): List<DeclaredPermissionEntry> {
        val visitedPerms = HashSet<String>()
        val entries = ArrayList<DeclaredPermissionEntry>()

        fun buildEntry(permInfo: PermissionInfo, isExternal: Boolean): DeclaredPermissionEntry {
            @Suppress("DEPRECATION")
            val rawLevel = permInfo.protectionLevel
            val tokens = formatProtectionTokens(rawLevel)
            val desc = runCatching {
                permInfo.loadDescription(pm)?.toString()?.takeIf { it.isNotBlank() }
            }.getOrNull()
            val fullName = permInfo.name ?: ""
            return DeclaredPermissionEntry(
                name = fullName,
                simpleName = fullName.substringAfterLast('.'),
                group = permInfo.group,
                protectionLevelString = tokens.joinToString("|"),
                isExternal = isExternal,
                description = desc
            )
        }

        fun collectComponentPermission(permName: String?) {
            if (permName.isNullOrBlank() || !visitedPerms.add(permName)) return
            val permInfo = runCatching {
                pm.getPermissionInfo(permName, PackageManager.GET_META_DATA)
            }.getOrNull() ?: PermissionInfo().apply {
                name = permName
            }
            entries.add(buildEntry(permInfo, isExternal = true))
        }

        // 1. Permissions declared by this package itself -> INTERNAL
        packageInfo.permissions?.forEach { permInfo ->
            val permName = permInfo.name
            if (!permName.isNullOrBlank() && visitedPerms.add(permName)) {
                entries.add(buildEntry(permInfo, isExternal = false))
            }
        }

        // 2. Permissions required by package components -> EXTERNAL
        packageInfo.activities?.forEach { collectComponentPermission(it.permission) }
        packageInfo.services?.forEach { collectComponentPermission(it.permission) }
        packageInfo.providers?.forEach {
            collectComponentPermission(it.readPermission)
            collectComponentPermission(it.writePermission)
        }
        packageInfo.receivers?.forEach { collectComponentPermission(it.permission) }

        return entries.sortedWith(
            compareBy<DeclaredPermissionEntry>({ it.isExternal }, { it.name.lowercase(Locale.ROOT) })
        )
    }

    private fun extractPermissions(pm: PackageManager, packageInfo: PackageInfo): List<PermissionEntry> {
        val reqPerms = packageInfo.requestedPermissions ?: return emptyList()
        val flags = packageInfo.requestedPermissionsFlags ?: IntArray(reqPerms.size)

        return reqPerms.indices.map { i ->
            val permName = reqPerms[i]
            val reqFlag = if (i < flags.size) flags[i] else 0
            val isGranted = (reqFlag and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
            val permInfo = runCatching { pm.getPermissionInfo(permName, 0) }.getOrNull()
            @Suppress("DEPRECATION")
            val rawLevel = permInfo?.protectionLevel
            val baseLevel = rawLevel?.and(PermissionInfo.PROTECTION_MASK_BASE)
            val isDangerous = baseLevel == PermissionInfo.PROTECTION_DANGEROUS
            val appOpCode = AppOpsCompat.permissionToOpCode(permName)

            val tokens = formatProtectionTokens(rawLevel).toMutableList()
            if (HTarget.S && (reqFlag and PackageInfo.REQUESTED_PERMISSION_NEVER_FOR_LOCATION) != 0) {
                tokens.add("neverForLocation")
            }
            tokens.add(if (isGranted) "granted" else "revoked")

            val desc = runCatching {
                permInfo?.loadDescription(pm)?.toString()?.takeIf { it.isNotBlank() }
            }.getOrNull() ?: permName
            val simple = permName.substringAfterLast('.')
            PermissionEntry(
                name = permName,
                simpleName = simple,
                isGranted = isGranted,
                protectionLevelString = tokens.joinToString("|"),
                description = desc,
                definingPackage = permInfo?.packageName,
                isDangerous = isDangerous,
                isRuntime = isDangerous,
                appOpCode = appOpCode
            )
        }.sortedWith(compareBy({ it.simpleName.lowercase(Locale.ROOT) }, { it.name }))
    }

    private fun formatProtectionTokens(level: Int?): List<String> {
        if (level == null) return listOf("normal")
        val base = level and PermissionInfo.PROTECTION_MASK_BASE
        val baseStr = when (base) {
            PermissionInfo.PROTECTION_NORMAL -> "normal"
            PermissionInfo.PROTECTION_DANGEROUS -> "dangerous"
            PermissionInfo.PROTECTION_SIGNATURE -> "signature"
            @Suppress("DEPRECATION")
            PermissionInfo.PROTECTION_SIGNATURE_OR_SYSTEM -> "signatureOrSystem"
            PROTECTION_INTERNAL_BASE -> "internal"
            else -> "custom"
        }
        val tokens = mutableListOf(baseStr)
        if (level and PermissionInfo.PROTECTION_FLAG_PRIVILEGED != 0) tokens.add("privileged")
        if (level and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0) tokens.add("development")
        if (level and PermissionInfo.PROTECTION_FLAG_APPOP != 0) tokens.add("appop")
        if (level and PermissionInfo.PROTECTION_FLAG_PRE23 != 0) tokens.add("pre23")
        if (level and PermissionInfo.PROTECTION_FLAG_INSTALLER != 0) tokens.add("installer")
        if (level and PermissionInfo.PROTECTION_FLAG_VERIFIER != 0) tokens.add("verifier")
        if (level and PermissionInfo.PROTECTION_FLAG_PREINSTALLED != 0) tokens.add("preinstalled")
        if (HTarget.O && level and PermissionInfo.PROTECTION_FLAG_SETUP != 0) tokens.add("setup")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1 &&
            level and PermissionInfo.PROTECTION_FLAG_INSTANT != 0
        ) tokens.add("instant")
        if (HTarget.P && level and PermissionInfo.PROTECTION_FLAG_RUNTIME_ONLY != 0) tokens.add("runtimeOnly")
        return tokens
    }

    private fun extractCertificates(
        context: Context,
        packageInfo: PackageInfo,
        signatureSchemes: ApkSignatureSchemes
    ): List<CertificateEntry> {
        val certList = mutableListOf<CertificateEntry>()
        val certFactory = CertificateFactory.getInstance("X.509")

        val signatures: Array<Signature>? = if (HTarget.P) {
            val signingInfo = packageInfo.signingInfo
            if (signingInfo != null) {
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                packageInfo.signatures
            }
        } else {
            @Suppress("DEPRECATION")
            packageInfo.signatures
        }

        signatures?.forEach { sig ->
            buildCertificateEntry(certFactory, sig.toByteArray(), isSourceStamp = false, signatureSchemes, context)
                ?.let { certList.add(it) }
        }

        val stampBytes = signatureSchemes.sourceStampCertBytes
        if (stampBytes != null) {
            buildCertificateEntry(certFactory, stampBytes, isSourceStamp = true, signatureSchemes, context)
                ?.let { certList.add(it) }
        }
        return certList
    }

    private fun buildCertificateEntry(
        certFactory: CertificateFactory,
        rawDerBytes: ByteArray,
        isSourceStamp: Boolean,
        schemes: ApkSignatureSchemes,
        context: Context
    ): CertificateEntry? = runCatching {
        val cert = certFactory.generateCertificate(ByteArrayInputStream(rawDerBytes)) as? X509Certificate
            ?: return@runCatching null
        val certBytes = cert.encoded
        val dateFormat = SimpleDateFormat.getDateInstance(SimpleDateFormat.MEDIUM, Locale.US)

        val pubKey = cert.publicKey
        val pubAlgo = pubKey.algorithm
        val pubFormat = pubKey.format
        var pubExponent: String? = null
        var pubModulusHex: String? = null
        var pubSizeBits: Int? = null
        when (pubKey) {
            is RSAPublicKey -> {
                pubExponent = pubKey.publicExponent.toString()
                pubSizeBits = pubKey.modulus.bitLength()
                pubModulusHex = pubKey.modulus.toByteArray()
                    .dropWhile { it == 0.toByte() }
                    .joinToString("") { "%02x".format(it) }
            }
            is ECPublicKey -> {
                pubSizeBits = pubKey.params?.order?.bitLength()
                pubModulusHex = formatBytesColon(pubKey.encoded)
            }
            else -> {
                pubModulusHex = formatBytesColon(pubKey.encoded)
            }
        }

        val extensionsLines = buildList {
            cert.criticalExtensionOIDs?.sorted()?.forEach { oid ->
                add("Critical: ${formatExtensionOid(oid, cert)}")
            }
            cert.nonCriticalExtensionOIDs?.sorted()?.forEach { oid ->
                add("Non-critical: ${formatExtensionOid(oid, cert)}")
            }
        }
        val extensionsSummary = extensionsLines.takeIf { it.isNotEmpty() }?.joinToString("\n")

        val isVerified = isSourceStamp && schemes.isSourceStampVerified
        val verificationNote = if (isSourceStamp && isVerified) {
            if (schemes.isGooglePlayStamp) {
                context.getString(R.string.signatures_stamp_verified_google_play)
            } else {
                context.getString(R.string.signatures_stamp_verified_generic)
            }
        } else null

        CertificateEntry(
            algorithm = cert.sigAlgName,
            subject = cert.subjectDN?.name ?: "Unknown",
            issuer = cert.issuerDN?.name ?: "Unknown",
            serialNumber = cert.serialNumber?.toString(16)?.uppercase(Locale.US) ?: "",
            validFrom = dateFormat.format(cert.notBefore),
            validUntil = dateFormat.format(cert.notAfter),
            sha256 = hashBytes(certBytes, "SHA-256"),
            sha1 = hashBytes(certBytes, "SHA-1"),
            md5 = hashBytes(certBytes, "MD5"),
            sha384 = hashBytes(certBytes, "SHA-384"),
            sha512 = hashBytes(certBytes, "SHA-512"),
            sigAlgOid = cert.sigAlgOID,
            signatureHex = formatBytesColon(cert.signature),
            publicKeyAlgorithm = pubAlgo,
            publicKeyFormat = pubFormat,
            publicKeyExponent = pubExponent,
            publicKeyModulusHex = pubModulusHex,
            publicKeySizeBits = pubSizeBits,
            extensionsSummary = extensionsSummary,
            isSourceStamp = isSourceStamp,
            isVerified = isVerified,
            verificationNote = verificationNote
        )
    }.getOrNull()

    private fun formatExtensionOid(oid: String, cert: X509Certificate): String {
        return when (oid) {
            "2.5.29.14" -> "subjectKeyIdentifier ($oid)"
            "2.5.29.15" -> "keyUsage ($oid)"
            "2.5.29.17" -> "subjectAltName ($oid)"
            "2.5.29.19" -> {
                val bc = cert.basicConstraints
                if (bc >= 0) "basicConstraints (CA, pathLen=$bc, $oid)"
                else "basicConstraints (non-CA, $oid)"
            }
            "2.5.29.35" -> "authorityKeyIdentifier ($oid)"
            "2.5.29.37" -> "extKeyUsage ($oid)"
            else -> oid
        }
    }

    private fun formatBytesColon(bytes: ByteArray): String =
        bytes.joinToString(":") { "%02X".format(it) }

    private fun hashBytes(bytes: ByteArray, algorithm: String): String {
        return runCatching {
            val md = MessageDigest.getInstance(algorithm)
            val digest = md.digest(bytes)
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrElse { "Error calculating $algorithm" }
    }

    private fun extractManifest(
        context: Context,
        appInfo: ApplicationInfo,
        packageInfo: PackageInfo,
        actCount: Int,
        recCount: Int,
        srvCount: Int,
        prvCount: Int,
        permCount: Int
    ): ManifestSummary {
        val metaDataList = mutableListOf<Pair<String, String>>()
        appInfo.metaData?.let { bundle ->
            for (key in bundle.keySet()) {
                val value = bundle.get(key)?.toString() ?: "null"
                metaDataList.add(key to value)
            }
        }

        val rawXml = runCatching {
            val res = context.packageManager.getResourcesForApplication(appInfo)
            res.assets.openXmlResourceParser("AndroidManifest.xml").use { parser ->
                val sb = StringBuilder()
                var indent = 0
                val indentUnit = "    "
                var eventType = parser.eventType
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    when (eventType) {
                        XmlPullParser.START_TAG -> {
                            sb.append(indentUnit.repeat(indent)).append("<").append(parser.name)
                            for (i in 0 until parser.attributeCount) {
                                val attrName = parser.getAttributeName(i)
                                val attrVal = parser.getAttributeValue(i)
                                sb.append("\n").append(indentUnit.repeat(indent + 1))
                                    .append(attrName).append("=\"").append(attrVal).append("\"")
                            }
                            sb.append(">\n")
                            indent++
                        }
                        XmlPullParser.END_TAG -> {
                            indent = maxOf(0, indent - 1)
                            sb.append(indentUnit.repeat(indent)).append("</").append(parser.name).append(">\n")
                        }
                        XmlPullParser.TEXT -> {
                            val text = parser.text?.trim()
                            if (!text.isNullOrEmpty()) {
                                sb.append(indentUnit.repeat(indent)).append(text).append("\n")
                            }
                        }
                    }
                    eventType = parser.next()
                }
                sb.toString()
            }
        }.getOrNull()

        return ManifestSummary(
            packageName = packageInfo.packageName,
            sharedUserId = packageInfo.sharedUserId,
            activitiesCount = actCount,
            servicesCount = srvCount,
            receiversCount = recCount,
            providersCount = prvCount,
            permissionsCount = permCount,
            metaData = metaDataList,
            rawXml = rawXml
        )
    }

    companion object {
        private const val PROTECTION_INTERNAL_BASE = 4
    }
}
