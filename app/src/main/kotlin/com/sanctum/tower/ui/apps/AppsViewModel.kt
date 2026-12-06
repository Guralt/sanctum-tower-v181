package com.sanctum.tower.ui.apps

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.HailApp
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.apps.batch.BatchActionType
import com.sanctum.tower.ui.apps.batch.BatchOpsExecutor
import com.sanctum.tower.ui.apps.batch.BatchProgress
import com.sanctum.tower.ui.apps.batch.BatchResult
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.FuzzySearch
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.NameComparator
import com.sanctum.tower.utils.NineKeySearch
import com.sanctum.tower.utils.PinyinSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsViewModel(application: Application) : AndroidViewModel(application) {
    val apps = MutableLiveData<List<ApplicationInfo>>()
    val isRefreshing = MutableLiveData(false)
    val query = MutableLiveData("")
    val displayApps = MutableLiveData<List<ApplicationInfo>>()

    private val _isInitialLoading = MutableLiveData(cachedApps == null)
    val isInitialLoading: LiveData<Boolean> = _isInitialLoading

    private val _selectedPackages = MutableLiveData<Set<String>>(emptySet())
    val selectedPackages: LiveData<Set<String>> = _selectedPackages

    private val _isSelectionMode = MutableLiveData(false)
    val isSelectionMode: LiveData<Boolean> = _isSelectionMode

    private val _isBatchRunning = MutableLiveData(false)
    val isBatchRunning: LiveData<Boolean> = _isBatchRunning

    private val _batchProgress = MutableLiveData<BatchProgress?>(null)
    val batchProgress: LiveData<BatchProgress?> = _batchProgress

    private val _batchResult = MutableLiveData<BatchResult?>(null)
    val batchResult: LiveData<BatchResult?> = _batchResult

    companion object {
        @Volatile
        private var cachedApps: List<ApplicationInfo>? = null

        @Volatile
        private var cachedInstallTimes: Map<String, Long> = emptyMap()

        @Volatile
        private var cachedUpdateTimes: Map<String, Long> = emptyMap()

        @Volatile
        private var cacheStale: Boolean = true

        @Volatile
        private var cacheVersion: Long = 0L

        private val cacheLock = Any()

        fun invalidateCache(clearLabels: Boolean = false) {
            synchronized(cacheLock) {
                cacheStale = true
                cachedApps = null
                cachedInstallTimes = emptyMap()
                cachedUpdateTimes = emptyMap()
                cacheVersion++
            }
            if (clearLabels) AppIconCache.clear()
        }

        fun markStateDirty() {
            synchronized(cacheLock) {
                cacheStale = true
                cacheVersion++
            }
        }

        fun isCacheStale(): Boolean = cacheStale

        fun currentCacheVersion(): Long = cacheVersion

        fun peekCachedApplications(): List<ApplicationInfo>? =
            if (!cacheStale) cachedApps else null

        fun getOrLoadInstalledApplications(forceRefresh: Boolean = false): List<ApplicationInfo> {
            if (!forceRefresh) {
                val current = cachedApps
                if (!cacheStale && current != null) {
                    return current
                }
            } else {
                invalidateCache(clearLabels = false)
            }
            val list = HPackages.getInstalledApplicationsPruned()
            HailData.pruneGoneCheckedApps()
            synchronized(cacheLock) {
                cachedApps = list
                cacheStale = false
                cacheVersion++
            }
            return list
        }
    }

    init {
        updateAppList(force = false)
    }

    private var loadJob: Job? = null
    private var labelWarmupJob: Job? = null
    private var refreshJob: Job? = null
    private var refreshStateJob: Job? = null
    private var filterJob: Job? = null
    private var batchJob: Job? = null

    @Volatile
    private var pendingFilterAfterBatch: Boolean = false

    /**
     * Delaying changes to the refreshing state prevents the progress bar from flickering.
     * */
    private fun postRefreshState(state: Boolean, delayTime: Long = 200L) {
        if (!state) {
            refreshStateJob?.cancel()
            isRefreshing.postValue(false)
        } else if (refreshStateJob == null || refreshStateJob!!.isCompleted) {
            refreshStateJob = viewModelScope.launch {
                delay(delayTime)
                isRefreshing.postValue(true)
            }
        }
    }

    fun finishRefreshing() {
        _isInitialLoading.postValue(false)
        postRefreshState(false)
    }

    fun postQuery(text: String, delayTime: Long = 300L) {
        refreshJob?.cancel()
        if (delayTime == 0L)
            query.postValue(text)
        else {
            refreshJob = viewModelScope.launch {
                delay(delayTime)
                query.postValue(text)
            }
        }
    }

    fun refreshIfStale() {
        if (_isBatchRunning.value == true) return
        if (loadJob?.isActive == true) return
        if (cacheStale) {
            updateAppList(force = true)
        }
    }

    fun enterSelection(packageName: String) {
        if (_isBatchRunning.value == true) return
        _isSelectionMode.value = true
        val updated = _selectedPackages.value.orEmpty().toMutableSet()
        updated.add(packageName)
        _selectedPackages.value = updated
    }

    fun toggleSelection(packageName: String) {
        if (_isBatchRunning.value == true || _isSelectionMode.value != true) return
        val updated = _selectedPackages.value.orEmpty().toMutableSet()
        if (!updated.add(packageName)) {
            updated.remove(packageName)
        }
        _selectedPackages.value = updated
    }

    fun selectAllDisplayed() {
        if (_isBatchRunning.value == true || _isSelectionMode.value != true) return
        val displayed = displayApps.value.orEmpty().mapTo(LinkedHashSet()) { it.packageName }
        _selectedPackages.value = displayed
    }

    fun invertDisplayedSelection() {
        if (_isBatchRunning.value == true || _isSelectionMode.value != true) return
        val current = _selectedPackages.value.orEmpty().toMutableSet()
        displayApps.value.orEmpty().forEach { info ->
            if (!current.add(info.packageName)) {
                current.remove(info.packageName)
            }
        }
        _selectedPackages.value = current
    }

    fun clearSelection() {
        if (_isBatchRunning.value == true) return
        _selectedPackages.value = emptySet()
        _isSelectionMode.value = false
    }

    fun getSelectedTargets(): List<ApplicationInfo> {
        val selected = _selectedPackages.value.orEmpty()
        if (selected.isEmpty()) return emptyList()
        return apps.value.orEmpty().filter { it.packageName in selected }
    }

    fun executeBatch(action: BatchActionType) {
        if (_isBatchRunning.value == true) return
        val targets = getSelectedTargets()
        if (targets.isEmpty()) return
        if (batchJob?.isActive == true) return

        _isBatchRunning.value = true
        _batchProgress.value = null
        batchJob = viewModelScope.launch {
            val result = BatchOpsExecutor.execute(getApplication(), action, targets) { progress ->
                _batchProgress.postValue(progress)
            }
            _batchProgress.value = null
            _isBatchRunning.value = false

            if (!result.requiresWorkingMode && !result.shizukuRootRequired && result.shizukuUnavailableReason == null) {
                clearSelection()
                pendingFilterAfterBatch = false
                updateAppList(force = true)
            } else if (pendingFilterAfterBatch) {
                pendingFilterAfterBatch = false
                updateDisplayAppList()
            }
            _batchResult.value = result
        }
    }

    fun consumeBatchResult() {
        _batchResult.value = null
    }

    /**
     * Loads installed applications on Dispatchers.IO and populates the shared memory cache.
     * Coalesces duplicate triggers when a load is already in flight and warms non-visible
     * labels lazily after the first display list renders.
     * */
    fun updateAppList(force: Boolean = true, immediateIndicator: Boolean = false) {
        if (loadJob?.isActive == true) {
            if (immediateIndicator && !(displayApps.value.isNullOrEmpty() && apps.value.isNullOrEmpty())) {
                refreshStateJob?.cancel()
                isRefreshing.value = true
            }
            return
        }
        loadJob = viewModelScope.launch {
            var handedOff = false
            try {
                if (force) {
                    invalidateCache(clearLabels = false)
                }
                val currentCached = cachedApps
                if (!force && !cacheStale && currentCached != null) {
                    handedOff = true
                    apps.postValue(currentCached)
                    return@launch
                }

                if (displayApps.value.isNullOrEmpty() && apps.value.isNullOrEmpty()) {
                    _isInitialLoading.postValue(true)
                } else if (immediateIndicator) {
                    refreshStateJob?.cancel()
                    isRefreshing.value = true
                } else {
                    postRefreshState(true)
                }
                val loaded = withContext(Dispatchers.IO) {
                    val list = HPackages.getInstalledApplicationsPruned()
                    HailData.pruneGoneCheckedApps()
                    synchronized(cacheLock) {
                        cachedApps = list
                        cacheStale = false
                        cacheVersion++
                    }
                    list
                }
                handedOff = true
                apps.postValue(loaded)
            } finally {
                if (!handedOff || !apps.hasActiveObservers()) {
                    _isInitialLoading.postValue(false)
                    postRefreshState(false)
                }
            }
        }
    }

    /**
     * The list that the user actually sees.
     *
     * This method filters and rearranges `apps` into `displayApps` off the main thread.
     * Suspends redraws while a batch operation is in flight to avoid race conditions.
     * */
    fun updateDisplayAppList() {
        if (_isBatchRunning.value == true) {
            pendingFilterAfterBatch = true
            return
        }
        val list = apps.value
        if (list == null) {
            _isInitialLoading.postValue(false)
            postRefreshState(false)
            return
        }
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            try {
                if (_isInitialLoading.value != true) {
                    postRefreshState(true)
                }
                val result = filterList(list, query.value)
                displayApps.postValue(result)
                scheduleLabelWarmup(list)
            } finally {
                _isInitialLoading.postValue(false)
                postRefreshState(false)
            }
        }
    }

    private fun scheduleLabelWarmup(appList: List<ApplicationInfo>) {
        if (appList.isEmpty()) return
        labelWarmupJob?.cancel()
        labelWarmupJob = viewModelScope.launch(Dispatchers.IO) {
            val pm = getApplication<HailApp>().packageManager
            for (info in appList) {
                ensureActive()
                AppIconCache.getLabel(info, pm)
            }
        }
    }

    private fun ensureTimestampCache() {
        if (cachedInstallTimes.isNotEmpty() && cachedUpdateTimes.isNotEmpty()) return
        val packages = HPackages.getInstalledPackages()
        val installMap = HashMap<String, Long>(packages.size)
        val updateMap = HashMap<String, Long>(packages.size)
        for (pkgInfo in packages) {
            installMap[pkgInfo.packageName] = pkgInfo.firstInstallTime
            updateMap[pkgInfo.packageName] = pkgInfo.lastUpdateTime
        }
        cachedInstallTimes = installMap
        cachedUpdateTimes = updateMap
    }

    private val ApplicationInfo.isSystemApp: Boolean
        get() = flags and ApplicationInfo.FLAG_SYSTEM == ApplicationInfo.FLAG_SYSTEM

    private val ApplicationInfo.isAppFrozen: Boolean
        get() = AppManager.isAppFrozen(this)

    private suspend fun filterList(
        appList: List<ApplicationInfo>,
        query: String?
    ): List<ApplicationInfo> {
        val pm = getApplication<HailApp>().packageManager
        return withContext(Dispatchers.Default) {
            val activeQuery = query?.takeIf { it.isNotEmpty() }
            val filtered = appList.filter { info ->
                val matchesType = (HailData.filterUserApps && !info.isSystemApp) ||
                    (HailData.filterSystemApps && info.isSystemApp)
                if (!matchesType) return@filter false

                val frozen = info.isAppFrozen
                val matchesState = (HailData.filterFrozenApps && frozen) ||
                    (HailData.filterUnfrozenApps && !frozen)
                if (!matchesState) return@filter false

                if (activeQuery == null) return@filter true

                val label = AppIconCache.getLabel(info, pm)
                (HailData.nineKeySearch && NineKeySearch.search(activeQuery, info.packageName, label)) ||
                    FuzzySearch.search(info.packageName, activeQuery) ||
                    FuzzySearch.search(label, activeQuery) ||
                    PinyinSearch.searchPinyinAll(label, activeQuery)
            }

            when (HailData.sortBy) {
                HailData.SORT_INSTALL -> {
                    withContext(Dispatchers.IO) { ensureTimestampCache() }
                    filtered.sortedBy { cachedInstallTimes[it.packageName] ?: 0L }
                }

                HailData.SORT_UPDATE -> {
                    withContext(Dispatchers.IO) { ensureTimestampCache() }
                    filtered.sortedByDescending { cachedUpdateTimes[it.packageName] ?: 0L }
                }

                else -> filtered.sortedWith(NameComparator)
            }
        }
    }
}