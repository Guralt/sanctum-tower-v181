package com.sanctum.tower.ui.running

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.running.AppProcessItem
import com.sanctum.tower.running.ProcFs
import com.sanctum.tower.running.ProcessBackend
import com.sanctum.tower.running.ProcessParser
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HShell
import com.sanctum.tower.utils.HShizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

enum class RunningPrivilege {
    SHIZUKU_ROOT,
    SHIZUKU_ADB,
    ROOT,
    PRIVAPP,
    READ_ONLY;

    val isShizuku: Boolean
        get() = this == SHIZUKU_ROOT || this == SHIZUKU_ADB

    val isRoot: Boolean
        get() = this == SHIZUKU_ROOT || this == ROOT

    val canForceStop: Boolean
        get() = this != READ_ONLY

    val isReadOnly: Boolean
        get() = this == READ_ONLY
}

data class RunningUiState(
    val privilege: RunningPrivilege = RunningPrivilege.READ_ONLY,
    val memoryInfo: ProcFs.MemoryInfo? = null,
    val allGroups: List<AppProcessItem> = emptyList(),
    val totalProcessCount: Int = 0,
    val isLoading: Boolean = false,
    val isMutating: Boolean = false,
    val query: String = "",
    val appsOnly: Boolean = true,
    val userAppsOnly: Boolean = false
)

class RunningViewModel : ViewModel() {

    private val _uiState = MutableLiveData(RunningUiState())
    val uiState: LiveData<RunningUiState> = _uiState

    private var loadJob: Job? = null

    fun ensureLoaded(context: Context) {
        val current = _uiState.value
        if (current != null && (current.isLoading || current.allGroups.isNotEmpty() || current.memoryInfo != null)) {
            return
        }
        loadProcesses(context)
    }

    fun loadProcesses(context: Context) {
        val appContext = context.applicationContext
        loadJob?.cancel()
        val prev = _uiState.value ?: RunningUiState()
        _uiState.value = prev.copy(isLoading = true)

        loadJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val privilege = resolvePrivilege()
                val memoryInfo = ProcFs.readMemoryInfo(appContext)
                val backend = createBackend(appContext, privilege)
                val parsed = ProcessParser.parse(backend)
                Triple(privilege, memoryInfo, parsed)
            }
            val latest = _uiState.value ?: RunningUiState()
            _uiState.value = latest.copy(
                privilege = loaded.first,
                memoryInfo = loaded.second,
                allGroups = loaded.third.appGroups,
                totalProcessCount = loaded.third.totalProcessCount,
                isLoading = false
            )
        }
    }

    fun setQuery(query: String) {
        val current = _uiState.value ?: return
        if (current.query == query) return
        _uiState.value = current.copy(query = query)
    }

    fun setAppsOnly(appsOnly: Boolean) {
        val current = _uiState.value ?: return
        if (current.appsOnly == appsOnly) return
        _uiState.value = current.copy(appsOnly = appsOnly)
    }

    fun setUserAppsOnly(userAppsOnly: Boolean) {
        val current = _uiState.value ?: return
        if (current.userAppsOnly == userAppsOnly) return
        _uiState.value = current.copy(userAppsOnly = userAppsOnly)
    }

    fun forceStopApp(context: Context, packageName: String, onComplete: (Boolean) -> Unit) {
        val appContext = context.applicationContext
        val current = _uiState.value ?: RunningUiState()
        if (current.isMutating || packageName == BuildConfig.APPLICATION_ID) {
            onComplete(false)
            return
        }
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                AppManager.forceStopApp(packageName)
            }
            val latest = _uiState.value ?: RunningUiState()
            _uiState.value = latest.copy(isMutating = false)
            if (success) {
                loadProcesses(appContext)
            }
            onComplete(success)
        }
    }

    fun toggleFreezeApp(
        context: Context,
        packageName: String,
        targetFrozen: Boolean,
        onComplete: (Boolean) -> Unit
    ) {
        val appContext = context.applicationContext
        val current = _uiState.value ?: RunningUiState()
        if (current.isMutating || packageName == BuildConfig.APPLICATION_ID) {
            onComplete(false)
            return
        }
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                AppManager.setAppFrozen(packageName, targetFrozen)
            }
            val latest = _uiState.value ?: RunningUiState()
            _uiState.value = latest.copy(isMutating = false)
            if (success) {
                loadProcesses(appContext)
            }
            onComplete(success)
        }
    }

    private fun resolvePrivilege(): RunningPrivilege {
        val workingMode = HailData.workingMode
        return when {
            workingMode.startsWith(HailData.SHIZUKU) -> {
                val ready = runCatching {
                    Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                when {
                    !ready -> RunningPrivilege.READ_ONLY
                    HShizuku.isRoot -> RunningPrivilege.SHIZUKU_ROOT
                    else -> RunningPrivilege.SHIZUKU_ADB
                }
            }

            workingMode.startsWith(HailData.SU) || workingMode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) RunningPrivilege.ROOT else RunningPrivilege.READ_ONLY
            }

            workingMode.startsWith(HailData.PRIVAPP) -> {
                if (HPackages.isPrivilegedApp(BuildConfig.APPLICATION_ID)) {
                    RunningPrivilege.PRIVAPP
                } else {
                    RunningPrivilege.READ_ONLY
                }
            }

            else -> {
                val shizukuReady = runCatching {
                    Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                when {
                    shizukuReady && HShizuku.isRoot -> RunningPrivilege.SHIZUKU_ROOT
                    shizukuReady -> RunningPrivilege.SHIZUKU_ADB
                    HPackages.isPrivilegedApp(BuildConfig.APPLICATION_ID) -> RunningPrivilege.PRIVAPP
                    else -> RunningPrivilege.READ_ONLY
                }
            }
        }
    }

    private fun createBackend(
        appContext: Context,
        privilege: RunningPrivilege
    ): ProcessBackend = object : ProcessBackend {

        private val am: ActivityManager? by lazy {
            appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }

        override fun queryFrameworkProcesses(): List<ProcessBackend.FrameworkProcessRecord> {
            val privilegedList = if (privilege.isShizuku) {
                HShizuku.getRunningAppProcesses()
            } else {
                emptyList()
            }
            val source = privilegedList.ifEmpty {
                runCatching { am?.runningAppProcesses.orEmpty() }.getOrDefault(emptyList())
            }
            val isPriv = privilege.isShizuku || privilege == RunningPrivilege.PRIVAPP
            return source.map { info ->
                ProcessBackend.FrameworkProcessRecord(
                    info.pid,
                    info.uid,
                    info.importance,
                    info.processName ?: "",
                    info.pkgList,
                    isPriv
                )
            }
        }

        override fun executePsCommand(): String? = when (privilege) {
            RunningPrivilege.SHIZUKU_ROOT,
            RunningPrivilege.SHIZUKU_ADB -> HShizuku.executePs()
            RunningPrivilege.ROOT -> HShell.executePs()
            RunningPrivilege.PRIVAPP,
            RunningPrivilege.READ_ONLY -> null
        }

        override fun queryPssKbBatch(pids: IntArray): Map<Int, Long> {
            if (pids.isEmpty()) return emptyMap()
            val memInfos = if (privilege.isShizuku) {
                HShizuku.getProcessMemoryInfo(pids)
            } else {
                runCatching { am?.getProcessMemoryInfo(pids) }.getOrNull()
            } ?: return emptyMap()

            val result = LinkedHashMap<Int, Long>(pids.size)
            val count = minOf(pids.size, memInfos.size)
            for (i in 0 until count) {
                val info = memInfos[i] ?: continue
                val pss = info.totalPss.toLong()
                if (pss > 0L) {
                    result[pids[i]] = pss
                }
            }
            return result
        }

        override fun queryInstalledApps(): List<ProcessBackend.AppMeta> {
            val pm = appContext.packageManager
            val apps = runCatching { HPackages.getInstalledApplications() }.getOrDefault(emptyList())
            return apps.map { info ->
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                val label = runCatching { AppIconCache.getLabel(info, pm).toString() }
                    .getOrDefault(info.packageName)
                val frozen = runCatching { AppManager.isAppFrozen(info) }.getOrDefault(false)
                ProcessBackend.AppMeta(
                    info.packageName,
                    info.uid,
                    label,
                    isSystem,
                    frozen
                )
            }
        }

        override fun shouldScanProcFs(): Boolean = true
    }
}
