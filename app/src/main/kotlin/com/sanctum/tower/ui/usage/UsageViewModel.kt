package com.sanctum.tower.ui.usage

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.usage.AppUsageStatsManager
import com.sanctum.tower.usage.PackageUsageInfo
import com.sanctum.tower.usage.TimeInterval
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UsageItemUi(
    val info: PackageUsageInfo,
    val isFrozen: Boolean
)

data class UsageUiState(
    val hasUsageAccess: Boolean = false,
    val intervalType: TimeInterval.IntervalType = TimeInterval.IntervalType.DAILY,
    val items: List<UsageItemUi> = emptyList(),
    val totalForegroundMs: Long = 0L,
    val isLoading: Boolean = false,
    val hasLoadedOnce: Boolean = false,
    val query: String = ""
)

class UsageViewModel : ViewModel() {

    private val _uiState = MutableLiveData(UsageUiState())
    val uiState: LiveData<UsageUiState> = _uiState

    private var loadJob: Job? = null

    fun ensureLoaded(context: Context) {
        val current = _uiState.value
        if (current != null && (current.isLoading || current.hasLoadedOnce)) {
            return
        }
        loadUsage(context)
    }

    fun refreshIfPermissionChanged(context: Context) {
        val current = _uiState.value ?: return
        if (!current.hasLoadedOnce || current.isLoading) return
        val appContext = context.applicationContext
        val nowGranted = AppUsageStatsManager.hasUsageAccess(appContext)
        if (nowGranted != current.hasUsageAccess) {
            loadUsage(appContext)
        }
    }

    fun setInterval(context: Context, intervalType: TimeInterval.IntervalType) {
        val current = _uiState.value ?: return
        if (current.intervalType == intervalType && current.hasLoadedOnce) return
        _uiState.value = current.copy(intervalType = intervalType)
        loadUsage(context, intervalType)
    }

    fun setQuery(query: String) {
        val current = _uiState.value ?: return
        if (current.query == query) return
        _uiState.value = current.copy(query = query)
    }

    fun loadUsage(
        context: Context,
        intervalOverride: TimeInterval.IntervalType? = null
    ) {
        val appContext = context.applicationContext
        val prev = _uiState.value ?: UsageUiState()
        val intervalType = intervalOverride ?: prev.intervalType
        loadJob?.cancel()
        _uiState.value = prev.copy(intervalType = intervalType, isLoading = true)

        loadJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val granted = AppUsageStatsManager.hasUsageAccess(appContext)
                if (!granted) {
                    return@withContext Triple(false, emptyList<UsageItemUi>(), 0L)
                }
                val pm = appContext.packageManager
                val apps = runCatching { HPackages.getInstalledApplications() }.getOrDefault(emptyList())
                val frozenMap = HashMap<String, Boolean>(apps.size)
                val entries = ArrayList<AppUsageStatsManager.AppEntry>(apps.size)
                for (info in apps) {
                    val label = runCatching { AppIconCache.getLabel(info, pm) }
                        .getOrDefault(info.packageName)
                    val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    val frozen = runCatching { AppManager.isAppFrozen(info) }.getOrDefault(false)
                    frozenMap[info.packageName] = frozen
                    entries.add(AppUsageStatsManager.AppEntry(info.packageName, label, info.uid, isSystem))
                }
                val interval = TimeInterval.forType(intervalType)
                val stats = AppUsageStatsManager.getInstance()
                    .queryAllAppsUsage(appContext, entries, interval)
                val items = stats.map { item ->
                    UsageItemUi(
                        info = item,
                        isFrozen = frozenMap[item.packageName] ?: false
                    )
                }
                val totalFg = items.sumOf { it.info.foregroundTimeMs }
                Triple(true, items, totalFg)
            }
            val latest = _uiState.value ?: UsageUiState()
            _uiState.value = latest.copy(
                hasUsageAccess = loaded.first,
                items = loaded.second,
                totalForegroundMs = loaded.third,
                isLoading = false,
                hasLoadedOnce = true
            )
        }
    }
}
