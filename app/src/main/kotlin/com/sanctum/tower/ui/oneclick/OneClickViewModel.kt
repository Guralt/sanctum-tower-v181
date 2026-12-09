package com.sanctum.tower.ui.oneclick

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rosan.dhizuku.api.Dhizuku
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.HailApp
import com.sanctum.tower.R
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.DirtyDataUpdater
import com.sanctum.tower.app.HailData
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.ScenarioMode
import com.sanctum.tower.autoclick.service.AutoClickForegroundService
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.dimmer.DimmerOverlayMode
import com.sanctum.tower.dimmer.DimmerPreferences
import com.sanctum.tower.dimmer.DimmerStyle
import com.sanctum.tower.oneclick.OneClickCandidate
import com.sanctum.tower.oneclick.OneClickExclusionPolicy
import com.sanctum.tower.oneclick.OneClickMacroType
import com.sanctum.tower.oneclick.OneClickPlan
import com.sanctum.tower.oneclick.OneClickResult
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HIsland
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HPolicy
import com.sanctum.tower.utils.HShell
import com.sanctum.tower.utils.HDaemon
import com.sanctum.tower.utils.HSystem
import com.sanctum.tower.utils.HTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class OneClickAppEntry(
    val packageName: String,
    val label: String,
    val applicationInfo: ApplicationInfo,
    val isSystemApp: Boolean,
    val isPersistent: Boolean,
    val isFrozen: Boolean,
    val isStopped: Boolean,
    val isProtected: Boolean,
    val isWhitelisted: Boolean
) {
    fun toCandidate(): OneClickCandidate = OneClickCandidate(
        packageName,
        label,
        isSystemApp,
        isPersistent,
        isFrozen,
        isStopped,
        false
    )
}

data class MacroCapability(
    val supported: Boolean,
    val disabledReason: String? = null
)

data class OneClickExecutionProgress(
    val macroType: OneClickMacroType,
    val current: Int,
    val total: Int,
    val currentLabel: String,
    val cancelling: Boolean = false
)

data class OneClickAutoClickSummary(
    val scenarioCount: Int = 0,
    val regularCount: Int = 0,
    val smartCount: Int = 0,
    val runningScenarioName: String? = null
)

data class OneClickDimmerSummary(
    val isActive: Boolean = false,
    val intensityPercent: Int = DimmerPreferences.DEFAULT_INTENSITY,
    val style: DimmerStyle = DimmerStyle.EDGE_VIGNETTE,
    val activeMode: DimmerOverlayMode = DimmerOverlayMode.OFF,
    val useAccessibilityOverlay: Boolean = false
)

data class OneClickUiState(
    val isLoading: Boolean = false,
    val hasLoadedOnce: Boolean = false,
    val workingMode: String = HailData.workingMode,
    val workingModeLabel: String = "",
    val includeSystemApps: Boolean = false,
    val query: String = "",
    val showAllWhitelistApps: Boolean = false,
    val trimCapability: MacroCapability = MacroCapability(false),
    val freezeCapability: MacroCapability = MacroCapability(false),
    val forceStopCapability: MacroCapability = MacroCapability(false),
    val trimPlan: OneClickPlan? = null,
    val freezePlan: OneClickPlan? = null,
    val forceStopPlan: OneClickPlan? = null,
    val apps: List<OneClickAppEntry> = emptyList(),
    val visibleWhitelistApps: List<OneClickAppEntry> = emptyList(),
    val whitelistHiddenCount: Int = 0,
    val whitelistEmpty: Boolean = false,
    val whitelistCount: Int = 0,
    val autoClickSummary: OneClickAutoClickSummary = OneClickAutoClickSummary(),
    val dimmerSummary: OneClickDimmerSummary = OneClickDimmerSummary(),
    val executionProgress: OneClickExecutionProgress? = null,
    val pendingResult: OneClickResult? = null
) {
    val isRunning: Boolean get() = executionProgress != null
}

class OneClickViewModel : ViewModel() {

    private val _uiState = MutableLiveData(OneClickUiState())
    val uiState: LiveData<OneClickUiState> = _uiState

    private var loadJob: Job? = null
    private var volatileRefreshJob: Job? = null
    private var macroJob: Job? = null
    private var cachedDynamicProtected: Set<String> = emptySet()
    private var cachedForeground: Set<String> = emptySet()
    private var loadedAppsCacheVersion: Long = -1L

    fun ensureLoaded(context: Context) {
        val current = _uiState.value ?: OneClickUiState()
        if (current.hasLoadedOnce) {
            if (!current.isLoading && !current.isRunning &&
                (AppsViewModel.isCacheStale() || loadedAppsCacheVersion != AppsViewModel.currentCacheVersion())
            ) {
                loadSnapshot(context, forceRefresh = false)
            }
            return
        }
        if (current.isLoading) return

        val snapshot = cachedSnapshot
        val cacheVer = AppsViewModel.currentCacheVersion()
        if (snapshot != null && !AppsViewModel.isCacheStale() && cachedSnapshotVersion == cacheVer) {
            cachedDynamicProtected = snapshot.dynamicProtected
            cachedForeground = snapshot.foreground
            loadedAppsCacheVersion = cacheVer
            val whitelistSlice = computeVisibleWhitelist(
                apps = snapshot.entries,
                query = current.query,
                showAll = current.showAllWhitelistApps
            )
            _uiState.value = current.copy(
                isLoading = false,
                hasLoadedOnce = true,
                workingMode = snapshot.workingMode,
                workingModeLabel = snapshot.workingModeLabel,
                trimCapability = snapshot.trimCap,
                freezeCapability = snapshot.freezeCap,
                forceStopCapability = snapshot.forceStopCap,
                trimPlan = snapshot.trimPlan,
                freezePlan = snapshot.freezePlan,
                forceStopPlan = snapshot.forceStopPlan,
                apps = snapshot.entries,
                visibleWhitelistApps = whitelistSlice.visible,
                whitelistHiddenCount = whitelistSlice.hiddenCount,
                whitelistEmpty = whitelistSlice.isEmpty,
                whitelistCount = snapshot.entries.count { it.isWhitelisted },
                autoClickSummary = snapshot.autoClickSummary,
                dimmerSummary = buildDimmerSummary(context)
            )
            refreshVolatileState(context)
            return
        }

        loadSnapshot(context, forceRefresh = false)
    }

    fun loadSnapshot(context: Context, forceRefresh: Boolean = false) {
        val appContext = context.applicationContext
        loadJob?.cancel()
        volatileRefreshJob?.cancel()
        val prev = _uiState.value ?: OneClickUiState()
        _uiState.value = prev.copy(isLoading = true)

        val includeSystem = prev.includeSystemApps
        loadJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val mode = HailData.workingMode
                val modeLabel = resolveWorkingModeLabel(appContext, mode)
                val (trimCap, freezeCap, forceStopCap) = resolveCapabilities(appContext, mode)
                val whitelist = HailData.getWhitelistedPackages()
                val dynamicProtected = collectDynamicProtectedPackages(appContext)
                val foreground = collectForegroundPackages(appContext)

                val pm = appContext.packageManager
                val installed = runCatching {
                    AppsViewModel.getOrLoadInstalledApplications(forceRefresh = forceRefresh)
                }.getOrDefault(emptyList())
                val cacheVer = AppsViewModel.currentCacheVersion()

                val entries = installed
                    .asSequence()
                    .filter { !HPackages.isAppUninstalled(it) && it.packageName != BuildConfig.APPLICATION_ID }
                    .map { info ->
                        val pkg = info.packageName
                        val label = runCatching { AppIconCache.getLabel(info, pm).toString() }
                            .getOrDefault(pkg)
                        val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        val isPersistent = (info.flags and ApplicationInfo.FLAG_PERSISTENT) != 0
                        val isFrozen = runCatching { AppManager.isAppFrozen(info) }.getOrDefault(false)
                        val isStopped = HPackages.isAppStopped(info)
                        val isProtected = isPersistent ||
                            OneClickExclusionPolicy.isCriticalPackage(pkg, dynamicProtected)
                        OneClickAppEntry(
                            packageName = pkg,
                            label = label,
                            applicationInfo = info,
                            isSystemApp = isSystem,
                            isPersistent = isPersistent,
                            isFrozen = isFrozen,
                            isStopped = isStopped,
                            isProtected = isProtected,
                            isWhitelisted = pkg in whitelist
                        )
                    }
                    .sortedWith(
                        compareByDescending<OneClickAppEntry> { it.isWhitelisted }
                            .thenBy { it.label.lowercase(Locale.ROOT) }
                            .thenBy { it.packageName.lowercase(Locale.ROOT) }
                    )
                    .toList()

                val plans = recomputePlans(
                    entries = entries,
                    whitelist = whitelist,
                    foreground = foreground,
                    dynamicProtected = dynamicProtected,
                    includeSystemApps = includeSystem
                )
                val scenarios = AutoClickRepository.getAll(appContext)
                val autoClickSummary = buildAutoClickSummary(
                    appContext,
                    scenarios,
                    AutoClickForegroundService.sharedStatusFlow.value
                )
                val dimmerSummary = buildDimmerSummary(appContext)

                LoadedSnapshot(
                    workingMode = mode,
                    workingModeLabel = modeLabel,
                    trimCap = trimCap,
                    freezeCap = freezeCap,
                    forceStopCap = forceStopCap,
                    entries = entries,
                    whitelist = whitelist,
                    dynamicProtected = dynamicProtected,
                    foreground = foreground,
                    trimPlan = plans.first,
                    freezePlan = plans.second,
                    forceStopPlan = plans.third,
                    autoClickSummary = autoClickSummary,
                    dimmerSummary = dimmerSummary,
                    cacheVersion = cacheVer
                )
            }

            cachedDynamicProtected = loaded.dynamicProtected
            cachedForeground = loaded.foreground
            loadedAppsCacheVersion = loaded.cacheVersion
            cachedSnapshot = loaded
            cachedSnapshotVersion = loaded.cacheVersion

            val current = _uiState.value ?: OneClickUiState()
            val plans = if (current.includeSystemApps == includeSystem) {
                Triple(loaded.trimPlan, loaded.freezePlan, loaded.forceStopPlan)
            } else {
                withContext(Dispatchers.IO) {
                    recomputePlans(
                        entries = loaded.entries,
                        whitelist = loaded.whitelist,
                        foreground = loaded.foreground,
                        dynamicProtected = loaded.dynamicProtected,
                        includeSystemApps = current.includeSystemApps
                    )
                }
            }
            val whitelistSlice = computeVisibleWhitelist(
                apps = loaded.entries,
                query = current.query,
                showAll = current.showAllWhitelistApps
            )
            _uiState.value = current.copy(
                isLoading = false,
                hasLoadedOnce = true,
                workingMode = loaded.workingMode,
                workingModeLabel = loaded.workingModeLabel,
                trimCapability = loaded.trimCap,
                freezeCapability = loaded.freezeCap,
                forceStopCapability = loaded.forceStopCap,
                trimPlan = plans.first,
                freezePlan = plans.second,
                forceStopPlan = plans.third,
                apps = loaded.entries,
                visibleWhitelistApps = whitelistSlice.visible,
                whitelistHiddenCount = whitelistSlice.hiddenCount,
                whitelistEmpty = whitelistSlice.isEmpty,
                whitelistCount = loaded.entries.count { it.isWhitelisted },
                autoClickSummary = loaded.autoClickSummary,
                dimmerSummary = loaded.dimmerSummary
            )
        }
    }

    /**
     * Refreshes only cheap volatile state (working-mode capabilities, foreground set, dynamic
     * protected apps, whitelist flags, and AutoClick summary) when returning
     * to the One-Click tab while the shared installed-apps cache is still clean.
     */
    fun refreshVolatileState(context: Context) {
        val current = _uiState.value ?: return
        if (!current.hasLoadedOnce || current.isRunning || loadJob?.isActive == true) return

        if (AppsViewModel.isCacheStale() || loadedAppsCacheVersion != AppsViewModel.currentCacheVersion()) {
            loadSnapshot(context, forceRefresh = false)
            return
        }

        val appContext = context.applicationContext
        val includeSystem = current.includeSystemApps
        val baseEntries = current.apps
        volatileRefreshJob?.cancel()
        volatileRefreshJob = viewModelScope.launch {
            val volatile = withContext(Dispatchers.IO) {
                val mode = HailData.workingMode
                val modeLabel = resolveWorkingModeLabel(appContext, mode)
                val (trimCap, freezeCap, forceStopCap) = resolveCapabilities(appContext, mode)
                val whitelist = HailData.getWhitelistedPackages()
                val dynamicProtected = collectDynamicProtectedPackages(appContext)
                val foreground = collectForegroundPackages(appContext)

                var entriesChanged = false
                val updatedEntries = baseEntries.map { entry ->
                    val nextWhitelisted = entry.packageName in whitelist
                    val nextProtected = entry.isPersistent ||
                        OneClickExclusionPolicy.isCriticalPackage(entry.packageName, dynamicProtected)
                    if (nextWhitelisted != entry.isWhitelisted || nextProtected != entry.isProtected) {
                        entriesChanged = true
                        entry.copy(isWhitelisted = nextWhitelisted, isProtected = nextProtected)
                    } else {
                        entry
                    }
                }

                val plans = recomputePlans(
                    entries = updatedEntries,
                    whitelist = whitelist,
                    foreground = foreground,
                    dynamicProtected = dynamicProtected,
                    includeSystemApps = includeSystem
                )
                val autoClickSummary = buildAutoClickSummary(
                    appContext,
                    AutoClickRepository.getAll(appContext),
                    AutoClickForegroundService.sharedStatusFlow.value
                )
                val dimmerSummary = buildDimmerSummary(appContext)

                VolatileSnapshot(
                    workingMode = mode,
                    workingModeLabel = modeLabel,
                    trimCap = trimCap,
                    freezeCap = freezeCap,
                    forceStopCap = forceStopCap,
                    entries = if (entriesChanged) updatedEntries else baseEntries,
                    entriesChanged = entriesChanged,
                    whitelist = whitelist,
                    dynamicProtected = dynamicProtected,
                    foreground = foreground,
                    trimPlan = plans.first,
                    freezePlan = plans.second,
                    forceStopPlan = plans.third,
                    autoClickSummary = autoClickSummary,
                    dimmerSummary = dimmerSummary
                )
            }

            val latest = _uiState.value ?: return@launch
            if (!latest.hasLoadedOnce || latest.isLoading || latest.isRunning) return@launch

            cachedDynamicProtected = volatile.dynamicProtected
            cachedForeground = volatile.foreground

            val effectiveEntries = if (volatile.entriesChanged) volatile.entries else latest.apps
            val effectivePlans = if (latest.includeSystemApps == includeSystem) {
                Triple(volatile.trimPlan, volatile.freezePlan, volatile.forceStopPlan)
            } else {
                withContext(Dispatchers.IO) {
                    recomputePlans(
                        entries = effectiveEntries,
                        whitelist = volatile.whitelist,
                        foreground = volatile.foreground,
                        dynamicProtected = volatile.dynamicProtected,
                        includeSystemApps = latest.includeSystemApps
                    )
                }
            }
            val whitelistSlice = if (volatile.entriesChanged) {
                computeVisibleWhitelist(
                    apps = effectiveEntries,
                    query = latest.query,
                    showAll = latest.showAllWhitelistApps
                )
            } else {
                null
            }
            val nextState = latest.copy(
                workingMode = volatile.workingMode,
                workingModeLabel = volatile.workingModeLabel,
                trimCapability = volatile.trimCap,
                freezeCapability = volatile.freezeCap,
                forceStopCapability = volatile.forceStopCap,
                trimPlan = effectivePlans.first,
                freezePlan = effectivePlans.second,
                forceStopPlan = effectivePlans.third,
                apps = effectiveEntries,
                visibleWhitelistApps = whitelistSlice?.visible ?: latest.visibleWhitelistApps,
                whitelistHiddenCount = whitelistSlice?.hiddenCount ?: latest.whitelistHiddenCount,
                whitelistEmpty = whitelistSlice?.isEmpty ?: latest.whitelistEmpty,
                whitelistCount = if (volatile.entriesChanged) effectiveEntries.count { it.isWhitelisted } else latest.whitelistCount,
                autoClickSummary = volatile.autoClickSummary,
                dimmerSummary = volatile.dimmerSummary
            )

            cachedSnapshot?.let { existing ->
                if (cachedSnapshotVersion == loadedAppsCacheVersion) {
                    cachedSnapshot = existing.copy(
                        workingMode = volatile.workingMode,
                        workingModeLabel = volatile.workingModeLabel,
                        trimCap = volatile.trimCap,
                        freezeCap = volatile.freezeCap,
                        forceStopCap = volatile.forceStopCap,
                        entries = effectiveEntries,
                        whitelist = volatile.whitelist,
                        dynamicProtected = volatile.dynamicProtected,
                        foreground = volatile.foreground,
                        trimPlan = effectivePlans.first,
                        freezePlan = effectivePlans.second,
                        forceStopPlan = effectivePlans.third,
                        autoClickSummary = volatile.autoClickSummary,
                        dimmerSummary = volatile.dimmerSummary
                    )
                }
            }

            if (nextState != latest) {
                _uiState.value = nextState
            }
        }
    }

    fun onAutoClickScenariosChanged(total: Int, regular: Int, smart: Int) {
        val current = _uiState.value ?: return
        val prev = current.autoClickSummary
        if (prev.scenarioCount == total && prev.regularCount == regular && prev.smartCount == smart) {
            return
        }
        val nextSummary = prev.copy(
            scenarioCount = total,
            regularCount = regular,
            smartCount = smart
        )
        cachedSnapshot = cachedSnapshot?.copy(autoClickSummary = nextSummary)
        _uiState.value = current.copy(autoClickSummary = nextSummary)
    }

    fun onAutoClickRunningChanged(runningName: String?) {
        val current = _uiState.value ?: return
        val prev = current.autoClickSummary
        if (prev.runningScenarioName == runningName) return
        val nextSummary = prev.copy(runningScenarioName = runningName)
        cachedSnapshot = cachedSnapshot?.copy(autoClickSummary = nextSummary)
        _uiState.value = current.copy(autoClickSummary = nextSummary)
    }

    fun onDimmerChanged(context: Context) {
        val current = _uiState.value ?: return
        val nextSummary = buildDimmerSummary(context.applicationContext)
        if (current.dimmerSummary == nextSummary) return
        cachedSnapshot = cachedSnapshot?.copy(dimmerSummary = nextSummary)
        _uiState.value = current.copy(dimmerSummary = nextSummary)
    }

    fun resolveQuickLaunchScenario(context: Context): AutoClickScenario? {
        val lastId = AutoClickRepository.getLastScenarioId(context)
        if (!lastId.isNullOrBlank()) {
            AutoClickRepository.getById(lastId, context)?.let { return it }
        }
        return AutoClickRepository.getAll(context).firstOrNull()
    }

    fun setIncludeSystemApps(includeSystem: Boolean) {
        val current = _uiState.value ?: return
        if (current.includeSystemApps == includeSystem || current.isRunning) return
        val whitelist = HailData.getWhitelistedPackages()
        val plans = recomputePlans(
            entries = current.apps,
            whitelist = whitelist,
            foreground = cachedForeground,
            dynamicProtected = cachedDynamicProtected,
            includeSystemApps = includeSystem
        )
        _uiState.value = current.copy(
            includeSystemApps = includeSystem,
            trimPlan = plans.first,
            freezePlan = plans.second,
            forceStopPlan = plans.third
        )
    }

    fun setQuery(query: String) {
        val current = _uiState.value ?: return
        if (current.query == query) return
        val slice = computeVisibleWhitelist(
            apps = current.apps,
            query = query,
            showAll = current.showAllWhitelistApps
        )
        _uiState.value = current.copy(
            query = query,
            visibleWhitelistApps = slice.visible,
            whitelistHiddenCount = slice.hiddenCount,
            whitelistEmpty = slice.isEmpty
        )
    }

    fun toggleShowAllWhitelistApps() {
        val current = _uiState.value ?: return
        if (current.isRunning) return
        val nextShowAll = !current.showAllWhitelistApps
        val slice = computeVisibleWhitelist(
            apps = current.apps,
            query = current.query,
            showAll = nextShowAll
        )
        _uiState.value = current.copy(
            showAllWhitelistApps = nextShowAll,
            visibleWhitelistApps = slice.visible,
            whitelistHiddenCount = slice.hiddenCount,
            whitelistEmpty = slice.isEmpty
        )
    }

    fun toggleWhitelist(entry: OneClickAppEntry) {
        val current = _uiState.value ?: return
        if (current.isRunning) return
        val nextWhitelisted = !entry.isWhitelisted
        HailData.setWhitelisted(entry.packageName, nextWhitelisted)
        val updatedApps = current.apps.map { item ->
            if (item.packageName == entry.packageName) item.copy(isWhitelisted = nextWhitelisted)
            else item
        }
        val whitelist = HailData.getWhitelistedPackages()
        val plans = recomputePlans(
            entries = updatedApps,
            whitelist = whitelist,
            foreground = cachedForeground,
            dynamicProtected = cachedDynamicProtected,
            includeSystemApps = current.includeSystemApps
        )
        val slice = computeVisibleWhitelist(
            apps = updatedApps,
            query = current.query,
            showAll = current.showAllWhitelistApps
        )
        cachedSnapshot = cachedSnapshot?.copy(
            entries = updatedApps,
            whitelist = whitelist,
            trimPlan = plans.first,
            freezePlan = plans.second,
            forceStopPlan = plans.third
        )
        _uiState.value = current.copy(
            apps = updatedApps,
            visibleWhitelistApps = slice.visible,
            whitelistHiddenCount = slice.hiddenCount,
            whitelistEmpty = slice.isEmpty,
            whitelistCount = updatedApps.count { it.isWhitelisted },
            trimPlan = plans.first,
            freezePlan = plans.second,
            forceStopPlan = plans.third
        )
    }

    fun prepareFreshPlan(
        context: Context,
        macroType: OneClickMacroType,
        onReady: (OneClickPlan?) -> Unit
    ) {
        val current = _uiState.value
        if (current == null || current.isRunning) {
            onReady(null)
            return
        }
        val capability = when (macroType) {
            OneClickMacroType.TRIM_CACHES -> current.trimCapability
            OneClickMacroType.FREEZE_NON_WHITELISTED -> current.freezeCapability
            OneClickMacroType.FORCE_STOP_BACKGROUND -> current.forceStopCapability
        }
        if (!capability.supported) {
            onReady(null)
            return
        }

        val appContext = context.applicationContext
        val includeSystem = current.includeSystemApps
        val currentApps = current.apps
        viewModelScope.launch {
            val freshData = withContext(Dispatchers.IO) {
                val dynamicProtected = collectDynamicProtectedPackages(appContext)
                val foreground = collectForegroundPackages(appContext)
                val whitelist = HailData.getWhitelistedPackages()
                val candidates = currentApps.map { it.toCandidate() }
                val plan = OneClickExclusionPolicy.buildPlan(
                    macroType,
                    candidates,
                    whitelist,
                    foreground,
                    dynamicProtected,
                    BuildConfig.APPLICATION_ID,
                    includeSystem
                )
                Triple(plan, dynamicProtected, foreground)
            }
            cachedDynamicProtected = freshData.second
            cachedForeground = freshData.third
            val latest = _uiState.value
            if (latest != null) {
                _uiState.value = when (macroType) {
                    OneClickMacroType.TRIM_CACHES -> latest.copy(trimPlan = freshData.first)
                    OneClickMacroType.FREEZE_NON_WHITELISTED -> latest.copy(freezePlan = freshData.first)
                    OneClickMacroType.FORCE_STOP_BACKGROUND -> latest.copy(forceStopPlan = freshData.first)
                }
            }
            onReady(freshData.first)
        }
    }

    fun runMacro(context: Context, plan: OneClickPlan) {
        if (macroJob?.isActive == true) return
        val targets = plan.targets
        if (targets.isEmpty()) return

        val appContext = context.applicationContext
        val macroType = plan.macroType
        val total = targets.size
        _uiState.value = (_uiState.value ?: OneClickUiState()).copy(
            executionProgress = OneClickExecutionProgress(
                macroType = macroType,
                current = 0,
                total = total,
                currentLabel = targets.first().label
            ),
            pendingResult = null
        )

        macroJob = viewModelScope.launch {
            var succeeded = 0
            var failed = 0
            var cancelled = false
            var totalFreedBytes = 0L
            val pm = appContext.packageManager
            val ssm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
            } else null
            val storageUuid = StorageManager.UUID_DEFAULT

            try {
                for (index in targets.indices) {
                    if (!isActive) {
                        cancelled = true
                        break
                    }
                    val target = targets[index]
                    _uiState.value = (_uiState.value ?: OneClickUiState()).copy(
                        executionProgress = OneClickExecutionProgress(
                            macroType = macroType,
                            current = index + 1,
                            total = total,
                            currentLabel = target.label,
                            cancelling = _uiState.value?.executionProgress?.cancelling == true
                        )
                    )
                    val ok = withContext(Dispatchers.IO) {
                        if (target.packageName == BuildConfig.APPLICATION_ID) {
                            false
                        } else {
                            when (macroType) {
                                OneClickMacroType.TRIM_CACHES -> {
                                    var beforeCache = -1L
                                    val appInfo = runCatching { pm.getApplicationInfo(target.packageName, 0) }.getOrNull()
                                    if (ssm != null && appInfo != null) {
                                        val uuid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && appInfo.storageUuid != null) appInfo.storageUuid else storageUuid
                                        beforeCache = runCatching {
                                            ssm.queryStatsForPackage(uuid, target.packageName, Process.myUserHandle()).cacheBytes
                                        }.getOrDefault(-1L)
                                    }

                                    val trimOk = AppManager.clearAppCache(target.packageName)

                                    var afterCache = -1L
                                    if (ssm != null && appInfo != null) {
                                        val uuid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && appInfo.storageUuid != null) appInfo.storageUuid else storageUuid
                                        afterCache = runCatching {
                                            ssm.queryStatsForPackage(uuid, target.packageName, Process.myUserHandle()).cacheBytes
                                        }.getOrDefault(-1L)
                                    }

                                    if (beforeCache >= 0 && afterCache >= 0) {
                                        val freed = beforeCache - afterCache
                                        if (freed > 0) {
                                            totalFreedBytes += freed
                                        }
                                        trimOk && (afterCache < beforeCache || beforeCache == 0L)
                                    } else {
                                        trimOk
                                    }
                                }

                                OneClickMacroType.FREEZE_NON_WHITELISTED ->
                                    AppManager.setListFrozen(true, AppInfo(target.packageName)) != null

                                OneClickMacroType.FORCE_STOP_BACKGROUND ->
                                    AppManager.forceStopApp(target.packageName)
                            }
                        }
                    }
                    if (ok) succeeded++ else failed++
                }
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                if (macroType == OneClickMacroType.FREEZE_NON_WHITELISTED && succeeded > 0) {
                    withContext(Dispatchers.IO) {
                        DirtyDataUpdater.update(appContext)
                        AppsViewModel.invalidateCache(clearLabels = false)
                        HailApp.app.setAutoFreezeService()
                    }
                } else if (macroType == OneClickMacroType.FORCE_STOP_BACKGROUND && succeeded > 0) {
                    AppsViewModel.markStateDirty()
                }
                val skipped = (total - (succeeded + failed)).coerceAtLeast(0)
                val result = OneClickResult(
                    macroType,
                    total,
                    succeeded,
                    failed,
                    skipped,
                    cancelled,
                    totalFreedBytes
                )
                _uiState.value = (_uiState.value ?: OneClickUiState()).copy(
                    executionProgress = null,
                    pendingResult = result
                )
                loadSnapshot(appContext, forceRefresh = true)
            }
        }
    }

    fun cancelMacro() {
        val current = _uiState.value ?: return
        val progress = current.executionProgress ?: return
        _uiState.value = current.copy(executionProgress = progress.copy(cancelling = true))
        macroJob?.cancel()
    }

    fun consumeResult() {
        val current = _uiState.value ?: return
        if (current.pendingResult != null) {
            _uiState.value = current.copy(pendingResult = null)
        }
    }

    private fun computeVisibleWhitelist(
        apps: List<OneClickAppEntry>,
        query: String,
        showAll: Boolean
    ): WhitelistSlice {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val filtered = apps.filter { entry ->
                entry.label.contains(trimmed, ignoreCase = true) ||
                    entry.packageName.contains(trimmed, ignoreCase = true)
            }
            return WhitelistSlice(
                visible = filtered,
                hiddenCount = 0,
                isEmpty = filtered.isEmpty()
            )
        }
        if (showAll) {
            return WhitelistSlice(
                visible = apps,
                hiddenCount = 0,
                isEmpty = apps.isEmpty()
            )
        }
        val visible = ArrayList<OneClickAppEntry>(INITIAL_NON_WHITELISTED_LIMIT + 8)
        var nonWhitelistedIncluded = 0
        var hiddenCount = 0
        for (entry in apps) {
            if (entry.isWhitelisted) {
                visible.add(entry)
            } else if (nonWhitelistedIncluded < INITIAL_NON_WHITELISTED_LIMIT) {
                visible.add(entry)
                nonWhitelistedIncluded++
            } else {
                hiddenCount++
            }
        }
        return WhitelistSlice(
            visible = visible,
            hiddenCount = hiddenCount,
            isEmpty = apps.isEmpty()
        )
    }

    private fun buildAutoClickSummary(
        context: Context,
        scenarios: List<AutoClickScenario>,
        runtimeStatus: com.sanctum.tower.autoclick.model.AutoClickRuntimeStatus
    ): OneClickAutoClickSummary {
        val runningName = if (runtimeStatus.state == EngineRunState.RUNNING ||
            runtimeStatus.state == EngineRunState.PAUSED
        ) {
            runtimeStatus.scenarioName.ifBlank { context.getString(R.string.title_auto_click) }
        } else {
            null
        }
        return OneClickAutoClickSummary(
            scenarioCount = scenarios.size,
            regularCount = scenarios.count { it.mode == ScenarioMode.REGULAR },
            smartCount = scenarios.count { it.mode == ScenarioMode.SMART },
            runningScenarioName = runningName
        )
    }

    private fun buildDimmerSummary(context: Context): OneClickDimmerSummary {
        val config = DimmerPreferences.getConfig(context)
        val runtime = DimmerPreferences.runtimeFlow.value
        return OneClickDimmerSummary(
            isActive = runtime.isActive,
            intensityPercent = config.intensityPercent,
            style = config.style,
            activeMode = runtime.activeMode,
            useAccessibilityOverlay = config.useAccessibilityOverlay
        )
    }

    private fun recomputePlans(
        entries: List<OneClickAppEntry>,
        whitelist: Set<String>,
        foreground: Set<String>,
        dynamicProtected: Set<String>,
        includeSystemApps: Boolean
    ): Triple<OneClickPlan, OneClickPlan, OneClickPlan> {
        val candidates = entries.map { it.toCandidate() }
        val trim = OneClickExclusionPolicy.buildPlan(
            OneClickMacroType.TRIM_CACHES,
            candidates,
            whitelist,
            foreground,
            dynamicProtected,
            BuildConfig.APPLICATION_ID,
            includeSystemApps
        )
        val freeze = OneClickExclusionPolicy.buildPlan(
            OneClickMacroType.FREEZE_NON_WHITELISTED,
            candidates,
            whitelist,
            foreground,
            dynamicProtected,
            BuildConfig.APPLICATION_ID,
            includeSystemApps
        )
        val forceStop = OneClickExclusionPolicy.buildPlan(
            OneClickMacroType.FORCE_STOP_BACKGROUND,
            candidates,
            whitelist,
            foreground,
            dynamicProtected,
            BuildConfig.APPLICATION_ID,
            false
        )
        return Triple(trim, freeze, forceStop)
    }

    private fun resolveCapabilities(
        context: Context,
        mode: String
    ): Triple<MacroCapability, MacroCapability, MacroCapability> {
        val trimCap = when {
            mode.startsWith(HailData.SU) || mode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_trim_caches_unavailable_root))
            }

            mode.startsWith(HailData.SHIZUKU) -> {
                if (HDaemon.isReady) MacroCapability(true)
                else MacroCapability(
                    false,
                    HDaemon.getUnavailableReason(context)
                        ?: context.getString(R.string.oneclick_trim_caches_unavailable_shizuku)
                )
            }

            else -> MacroCapability(
                false,
                context.getString(R.string.oneclick_trim_caches_unavailable_mode)
            )
        }

        val freezeCap = when {
            mode == HailData.MODE_DEFAULT ->
                MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_idle))

            mode == HailData.MODE_SHIZUKU_HIDE -> when {
                !HDaemon.isReady ->
                    MacroCapability(
                        false,
                        HDaemon.getUnavailableReason(context)
                            ?: context.getString(R.string.oneclick_freeze_unavailable_shizuku)
                    )
                !HDaemon.isRoot ->
                    MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_shizuku_root))
                else -> MacroCapability(true)
            }

            mode.startsWith(HailData.SHIZUKU) -> {
                if (HDaemon.isReady) MacroCapability(true)
                else MacroCapability(
                    false,
                    HDaemon.getUnavailableReason(context)
                        ?: context.getString(R.string.oneclick_freeze_unavailable_shizuku)
                )
            }

            mode.startsWith(HailData.SU) || mode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_root))
            }

            mode.startsWith(HailData.OWNER) -> {
                if (HPolicy.isDeviceOwnerActive) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_owner))
            }

            mode.startsWith(HailData.DHIZUKU) -> {
                val ready = runCatching {
                    Dhizuku.init(HailApp.app) && Dhizuku.isPermissionGranted()
                }.getOrDefault(false)
                if (ready) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_dhizuku))
            }

            mode.startsWith(HailData.PRIVAPP) -> {
                if (HPackages.isPrivilegedApp(BuildConfig.APPLICATION_ID)) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_privapp))
            }

            mode == HailData.MODE_ISLAND_HIDE -> {
                if (HIsland.freezePermissionGranted()) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_island))
            }

            mode == HailData.MODE_ISLAND_SUSPEND -> {
                if (HIsland.suspendPermissionGranted()) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_island))
            }

            else -> MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_idle))
        }

        val forceStopCap = when {
            mode.startsWith(HailData.SU) || mode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_root))
            }

            mode.startsWith(HailData.SHIZUKU) -> {
                if (HDaemon.isReady) MacroCapability(true)
                else MacroCapability(
                    false,
                    HDaemon.getUnavailableReason(context)
                        ?: context.getString(R.string.oneclick_freeze_unavailable_shizuku)
                )
            }

            mode.startsWith(HailData.PRIVAPP) -> {
                if (HPackages.isPrivilegedApp(BuildConfig.APPLICATION_ID)) MacroCapability(true)
                else MacroCapability(false, context.getString(R.string.oneclick_freeze_unavailable_privapp))
            }

            else -> MacroCapability(
                false,
                context.getString(R.string.oneclick_force_stop_unavailable_mode)
            )
        }

        return Triple(trimCap, freezeCap, forceStopCap)
    }

    private fun resolveWorkingModeLabel(context: Context, mode: String): String {
        val resId = when (mode) {
            HailData.MODE_OWNER_HIDE -> R.string.mode_owner_hide
            HailData.MODE_OWNER_SUSPEND -> R.string.mode_owner_suspend
            HailData.MODE_DHIZUKU_HIDE -> R.string.mode_dhizuku_hide
            HailData.MODE_DHIZUKU_SUSPEND -> R.string.mode_dhizuku_suspend
            HailData.MODE_SU_STOP -> R.string.mode_su_stop
            HailData.MODE_SU_DISABLE -> R.string.mode_su_disable
            HailData.MODE_SU_HIDE -> R.string.mode_su_hide
            HailData.MODE_SU_SUSPEND -> R.string.mode_su_suspend
            HailData.MODE_SHIZUKU_STOP -> R.string.mode_shizuku_stop
            HailData.MODE_SHIZUKU_DISABLE -> R.string.mode_shizuku_disable
            HailData.MODE_SHIZUKU_HIDE -> R.string.mode_shizuku_hide
            HailData.MODE_SHIZUKU_SUSPEND -> R.string.mode_shizuku_suspend
            HailData.MODE_ISLAND_HIDE -> R.string.mode_island_hide
            HailData.MODE_ISLAND_SUSPEND -> R.string.mode_island_suspend
            HailData.MODE_PRIVAPP_STOP -> R.string.mode_privapp_stop
            HailData.MODE_PRIVAPP_DISABLE -> R.string.mode_privapp_disable
            HailData.MODE_JAILBREAK_DISABLE -> R.string.mode_jailbreak_disable
            else -> R.string.mode_default
        }
        return context.getString(resId)
    }

    private fun collectDynamicProtectedPackages(context: Context): Set<String> {
        val protectedSet = HashSet<String>()
        val pm = context.packageManager

        runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName?.let { protectedSet.add(it) }
        }
        runCatching {
            Telephony.Sms.getDefaultSmsPackage(context)?.let { protectedSet.add(it) }
        }
        runCatching {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            tm?.defaultDialerPackage?.let { protectedSet.add(it) }
        }
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { info ->
                info.packageName?.let { protectedSet.add(it) }
            }
        }
        runCatching {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.forEach { info ->
                    info.resolveInfo?.serviceInfo?.packageName?.let { protectedSet.add(it) }
                }
        }
        runCatching {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            dpm?.activeAdmins?.forEach { admin ->
                protectedSet.add(admin.packageName)
            }
        }
        return protectedSet
    }

    private fun collectForegroundPackages(context: Context): Set<String> {
        val fgSet = HashSet<String>()
        if (HSystem.checkOpUsageStats(context)) {
            runCatching {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                if (usm != null) {
                    val now = System.currentTimeMillis()
                    val stats = usm.queryUsageStats(
                        UsageStatsManager.INTERVAL_BEST,
                        now - 120_000L,
                        now
                    )
                    stats?.maxByOrNull { it.lastTimeUsed }?.packageName?.let { pkg ->
                        if (pkg != BuildConfig.APPLICATION_ID) fgSet.add(pkg)
                    }

                    val events = usm.queryEvents(now - 60_000L, now)
                    val ev = UsageEvents.Event()
                    val resumedType = if (HTarget.Q) {
                        UsageEvents.Event.ACTIVITY_RESUMED
                    } else {
                        @Suppress("DEPRECATION")
                        UsageEvents.Event.MOVE_TO_FOREGROUND
                    }
                    val pausedType = if (HTarget.Q) {
                        UsageEvents.Event.ACTIVITY_PAUSED
                    } else {
                        @Suppress("DEPRECATION")
                        UsageEvents.Event.MOVE_TO_BACKGROUND
                    }
                    var latestForegroundPkg: String? = null
                    while (events.hasNextEvent()) {
                        events.getNextEvent(ev)
                        if (ev.eventType == resumedType) {
                            if (ev.packageName != BuildConfig.APPLICATION_ID) {
                                latestForegroundPkg = ev.packageName
                            }
                        } else if (ev.eventType == pausedType &&
                            ev.packageName == latestForegroundPkg
                        ) {
                            latestForegroundPkg = null
                        }
                    }
                    latestForegroundPkg?.let { fgSet.add(it) }
                }
            }
        }

        val processes = if (HDaemon.isReady) {
            HDaemon.getRunningAppProcesses()
        } else {
            runCatching {
                (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                    ?.runningAppProcesses.orEmpty()
            }.getOrDefault(emptyList())
        }
        for (proc in processes) {
            if (proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) {
                proc.pkgList?.forEach { pkg ->
                    if (!pkg.isNullOrEmpty() && pkg != BuildConfig.APPLICATION_ID) {
                        fgSet.add(pkg)
                    }
                }
            }
        }
        return fgSet
    }

    private data class WhitelistSlice(
        val visible: List<OneClickAppEntry>,
        val hiddenCount: Int,
        val isEmpty: Boolean
    )

    private data class LoadedSnapshot(
        val workingMode: String,
        val workingModeLabel: String,
        val trimCap: MacroCapability,
        val freezeCap: MacroCapability,
        val forceStopCap: MacroCapability,
        val entries: List<OneClickAppEntry>,
        val whitelist: Set<String>,
        val dynamicProtected: Set<String>,
        val foreground: Set<String>,
        val trimPlan: OneClickPlan,
        val freezePlan: OneClickPlan,
        val forceStopPlan: OneClickPlan,
        val autoClickSummary: OneClickAutoClickSummary,
        val dimmerSummary: OneClickDimmerSummary,
        val cacheVersion: Long
    )

    private data class VolatileSnapshot(
        val workingMode: String,
        val workingModeLabel: String,
        val trimCap: MacroCapability,
        val freezeCap: MacroCapability,
        val forceStopCap: MacroCapability,
        val entries: List<OneClickAppEntry>,
        val entriesChanged: Boolean,
        val whitelist: Set<String>,
        val dynamicProtected: Set<String>,
        val foreground: Set<String>,
        val trimPlan: OneClickPlan,
        val freezePlan: OneClickPlan,
        val forceStopPlan: OneClickPlan,
        val autoClickSummary: OneClickAutoClickSummary,
        val dimmerSummary: OneClickDimmerSummary
    )

    companion object {
        private const val INITIAL_NON_WHITELISTED_LIMIT = 15

        @Volatile
        private var cachedSnapshot: LoadedSnapshot? = null

        @Volatile
        private var cachedSnapshotVersion: Long = -1L

        fun invalidateSnapshot() {
            cachedSnapshot = null
            cachedSnapshotVersion = -1L
        }
    }
}
