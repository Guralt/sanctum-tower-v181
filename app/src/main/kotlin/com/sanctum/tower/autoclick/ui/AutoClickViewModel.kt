package com.sanctum.tower.autoclick.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.RegularAction
import com.sanctum.tower.autoclick.model.ScenarioMode
import com.sanctum.tower.autoclick.storage.AutoClickBackupManager
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AutoClickFilter {
    ALL,
    REGULAR,
    SMART
}

data class AutoClickListUiState(
    val allScenarios: List<AutoClickScenario> = emptyList(),
    val filteredScenarios: List<AutoClickScenario> = emptyList(),
    val query: String = "",
    val filter: AutoClickFilter = AutoClickFilter.ALL
)

class AutoClickViewModel : ViewModel() {

    private val _query = MutableStateFlow("")
    private val _filter = MutableStateFlow(AutoClickFilter.ALL)

    val query: StateFlow<String> = _query.asStateFlow()
    val filter: StateFlow<AutoClickFilter> = _filter.asStateFlow()

    private val _errorMessages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val errorMessages: SharedFlow<Int> = _errorMessages.asSharedFlow()

    val uiState: StateFlow<AutoClickListUiState> = combine(
        AutoClickRepository.scenariosFlow,
        _query,
        _filter
    ) { all, q, f ->
        val trimmed = q.trim()
        val filtered = all.filter { sc ->
            val modeOk = when (f) {
                AutoClickFilter.ALL -> true
                AutoClickFilter.REGULAR -> sc.mode == ScenarioMode.REGULAR
                AutoClickFilter.SMART -> sc.mode == ScenarioMode.SMART
            }
            val queryOk = trimmed.isEmpty() || sc.name.contains(trimmed, ignoreCase = true)
            modeOk && queryOk
        }
        AutoClickListUiState(
            allScenarios = all,
            filteredScenarios = filtered,
            query = q,
            filter = f
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = AutoClickListUiState()
    )

    fun refresh(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            AutoClickRepository.loadAll(context.applicationContext)
        }
    }

    fun setQuery(q: String) {
        _query.value = q
    }

    fun setFilter(f: AutoClickFilter) {
        _filter.value = f
    }

    fun createRegularScenario(context: Context, onCreated: (AutoClickScenario.RegularScenario) -> Unit) {
        viewModelScope.launch {
            val created = withContext(Dispatchers.IO) {
                val appCtx = context.applicationContext
                val count = AutoClickRepository.getAll(appCtx)
                    .count { it.mode == ScenarioMode.REGULAR } + 1
                val name = appCtx.getString(R.string.autoclick_default_regular_name, count)
                val sc = AutoClickScenario.RegularScenario(
                    name = name,
                    steps = emptyList()
                )
                AutoClickRepository.putPendingDraft(sc)
                sc
            }
            onCreated(created)
        }
    }

    fun createSmartScenario(context: Context, onCreated: (AutoClickScenario.SmartScenario) -> Unit) {
        viewModelScope.launch {
            val created = withContext(Dispatchers.IO) {
                val appCtx = context.applicationContext
                val count = AutoClickRepository.getAll(appCtx)
                    .count { it.mode == ScenarioMode.SMART } + 1
                val name = appCtx.getString(R.string.autoclick_default_smart_name, count)
                val sc = AutoClickScenario.SmartScenario(name = name)
                AutoClickRepository.putPendingDraft(sc)
                sc
            }
            onCreated(created)
        }
    }

    fun renameScenario(context: Context, id: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AutoClickRepository.rename(id, newName, context.applicationContext)
        }
    }

    fun duplicateScenario(context: Context, id: String, copyName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AutoClickRepository.duplicate(id, copyName, context.applicationContext)
        }
    }

    fun deleteScenario(context: Context, id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AutoClickRepository.delete(id, context.applicationContext)
        }
    }

    fun exportScenarios(context: Context, uri: Uri, scenarios: List<AutoClickScenario>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                AutoClickBackupManager.exportScenariosToUri(
                    context.applicationContext,
                    uri,
                    scenarios
                )
            }.onFailure {
                _errorMessages.tryEmit(R.string.autoclick_export_failed)
            }
        }
    }

    fun importBackup(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                AutoClickBackupManager.importFromUri(context.applicationContext, uri)
            }.onFailure {
                _errorMessages.tryEmit(R.string.autoclick_import_failed)
            }
        }
    }
}
