package com.sanctum.tower.ui.debloat

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.R
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.debloat.DebloatCatalogLoader
import com.sanctum.tower.debloat.DebloatObject
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class DebloatFilter {
    ALL,
    SAFE,
    CAUTION,
    DANGEROUS
}

data class DebloatUiState(
    val isLoading: Boolean = true,
    val isMutating: Boolean = false,
    val hasLoadedOnce: Boolean = false,
    val workingMode: String = HailData.workingMode,
    val profiles: List<DebloatCatalogLoader.ManufacturerProfile> = emptyList(),
    val selectedProfileId: String = DebloatCatalogLoader.getDefaultProfileId(),
    val filter: DebloatFilter = DebloatFilter.ALL,
    val query: String = "",
    val installedMatches: List<DebloatObject> = emptyList()
) {
    val selectedProfile: DebloatCatalogLoader.ManufacturerProfile?
        get() = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.firstOrNull()
}

class DebloatViewModel : ViewModel() {

    private val _uiState = MutableLiveData(DebloatUiState())
    val uiState: LiveData<DebloatUiState> = _uiState

    private var loadJob: Job? = null

    fun ensureLoaded(context: Context) {
        val current = _uiState.value
        if (current != null && current.hasLoadedOnce) {
            refreshFreezeStatesOnly(context)
            return
        }
        loadCatalog(context)
    }

    fun refreshFreezeStatesOnly(context: Context) {
        val current = _uiState.value ?: return
        if (!current.hasLoadedOnce || current.isLoading || current.isMutating) return
        val appContext = context.applicationContext
        viewModelScope.launch {
            val (workingMode, updated) = withContext(Dispatchers.IO) {
                buildInstalledMatches(appContext)
            }
            val latest = _uiState.value ?: return@launch
            _uiState.value = latest.copy(
                workingMode = workingMode,
                installedMatches = updated
            )
        }
    }

    fun loadCatalog(context: Context) {
        val appContext = context.applicationContext
        val allLabel = appContext.getString(R.string.debloat_manufacturer_all)
        val current = _uiState.value ?: DebloatUiState()
        val profiles = current.profiles.ifEmpty {
            DebloatCatalogLoader.getAvailableProfiles(allLabel)
        }
        loadJob?.cancel()
        _uiState.value = current.copy(
            isLoading = true,
            workingMode = HailData.workingMode,
            profiles = profiles
        )
        loadJob = viewModelScope.launch {
            val (workingMode, matches) = withContext(Dispatchers.IO) {
                buildInstalledMatches(appContext)
            }
            val latest = _uiState.value ?: DebloatUiState()
            _uiState.value = latest.copy(
                isLoading = false,
                hasLoadedOnce = true,
                workingMode = workingMode,
                profiles = profiles,
                installedMatches = matches
            )
        }
    }

    fun setProfile(profileId: String) {
        val current = _uiState.value ?: return
        if (current.selectedProfileId == profileId) return
        _uiState.value = current.copy(selectedProfileId = profileId)
    }

    fun setFilter(filter: DebloatFilter) {
        val current = _uiState.value ?: return
        if (current.filter == filter) return
        _uiState.value = current.copy(filter = filter)
    }

    fun setQuery(query: String) {
        val current = _uiState.value ?: return
        if (current.query == query) return
        _uiState.value = current.copy(query = query)
    }

    fun freezePackages(
        context: Context,
        entries: List<DebloatObject>,
        onComplete: (succeeded: Int, failed: Int) -> Unit
    ) {
        val current = _uiState.value ?: return
        if (current.isMutating) {
            onComplete(0, entries.size)
            return
        }
        val targets = entries.filter { !it.isFrozen && it.packageName != BuildConfig.APPLICATION_ID }
        if (targets.isEmpty()) {
            onComplete(0, 0)
            return
        }
        val appContext = context.applicationContext
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val (counts, refreshed) = withContext(Dispatchers.IO) {
                val appInfos = targets.map { AppInfo(packageName = it.packageName) }.toTypedArray()
                AppManager.setListFrozen(true, *appInfos)

                var succeeded = 0
                var failed = 0
                for (target in targets) {
                    if (AppManager.isAppFrozen(target.packageName)) {
                        succeeded++
                    } else {
                        failed++
                    }
                }
                if (succeeded > 0) {
                    AppsViewModel.invalidateCache(clearLabels = false)
                }
                val updated = buildInstalledMatches(appContext)
                (succeeded to failed) to updated
            }
            val latest = _uiState.value ?: DebloatUiState()
            _uiState.value = latest.copy(
                isMutating = false,
                workingMode = refreshed.first,
                installedMatches = refreshed.second
            )
            onComplete(counts.first, counts.second)
        }
    }

    private fun buildInstalledMatches(context: Context): Pair<String, List<DebloatObject>> {
        val pm = context.packageManager
        val installedApps = HPackages.getInstalledApplications()
        val installedByPkg = HashMap<String, ApplicationInfo>(installedApps.size)
        for (appInfo in installedApps) {
            if (!HPackages.isAppUninstalled(appInfo) && appInfo.packageName != BuildConfig.APPLICATION_ID) {
                installedByPkg[appInfo.packageName] = appInfo
            }
        }

        val catalog = runCatching { DebloatCatalogLoader.loadCatalog(context) }
            .getOrDefault(emptyList())

        val matched = ArrayList<DebloatObject>(installedByPkg.size.coerceAtMost(256))
        for (raw in catalog) {
            val appInfo = installedByPkg[raw.packageName] ?: continue
            val copy = DebloatObject(
                raw.packageName,
                raw.getLabel(),
                raw.type,
                raw.description,
                raw.getRemoval(),
                raw.warning,
                raw.suggestionId,
                raw.getDependencies(),
                raw.getRequiredBy()
            )
            copy.setSuggestions(raw.getSuggestions())
            val isFrozen = AppManager.isAppFrozen(appInfo)
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val label = runCatching { AppIconCache.getLabel(appInfo, pm) }
                .getOrNull()
            copy.setInstalledInfo(true, isFrozen, isSystem, label)
            matched.add(copy)
        }

        matched.sortWith(
            compareBy<DebloatObject> { it.displayLabel.lowercase(Locale.ROOT) }
                .thenBy { it.packageName.lowercase(Locale.ROOT) }
        )
        return HailData.workingMode to matched
    }
}
