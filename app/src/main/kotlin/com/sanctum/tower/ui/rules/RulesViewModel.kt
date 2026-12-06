package com.sanctum.tower.ui.rules

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.rules.ComponentRule
import com.sanctum.tower.rules.GlobalPackageRuleSummary
import com.sanctum.tower.rules.RulesController
import com.sanctum.tower.rules.RulesPrivilege
import com.sanctum.tower.ui.details.ComponentRuleEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GlobalRulesUiState(
    val isLoading: Boolean = true,
    val isMutating: Boolean = false,
    val privilege: RulesPrivilege = RulesController.resolvePrivilege(),
    val summaries: List<GlobalPackageRuleSummary> = emptyList()
)

class RulesViewModel : ViewModel() {

    private val _uiState = MutableLiveData(GlobalRulesUiState())
    val uiState: LiveData<GlobalRulesUiState> = _uiState

    fun loadRules(context: Context) {
        val appContext = context.applicationContext
        val current = _uiState.value ?: GlobalRulesUiState()
        _uiState.value = current.copy(isLoading = current.summaries.isEmpty())
        viewModelScope.launch {
            val (privilege, summaries) = withContext(Dispatchers.IO) {
                RulesController.loadGlobalSummaries(appContext)
            }
            _uiState.value = GlobalRulesUiState(
                isLoading = false,
                isMutating = false,
                privilege = privilege,
                summaries = summaries
            )
        }
    }

    fun reapplyAllRules(context: Context, onComplete: (failures: Int) -> Unit) {
        val current = _uiState.value ?: return
        if (current.isMutating) {
            onComplete(-1)
            return
        }
        val appContext = context.applicationContext
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val (failures, reloaded) = withContext(Dispatchers.IO) {
                val failCount = RulesController.reapplyAllRules(appContext)
                failCount to RulesController.loadGlobalSummaries(appContext)
            }
            _uiState.value = GlobalRulesUiState(
                isLoading = false,
                isMutating = false,
                privilege = reloaded.first,
                summaries = reloaded.second
            )
            onComplete(failures)
        }
    }

    fun deleteSingleRule(
        context: Context,
        entry: ComponentRuleEntry,
        onComplete: (success: Boolean) -> Unit
    ) {
        val current = _uiState.value ?: return
        if (current.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val (success, reloaded) = withContext(Dispatchers.IO) {
                val ok = RulesController.deleteSingleRule(
                    appContext,
                    entry.packageName,
                    entry.componentName,
                    entry.type
                )
                ok to RulesController.loadGlobalSummaries(appContext)
            }
            _uiState.value = GlobalRulesUiState(
                isLoading = false,
                isMutating = false,
                privilege = reloaded.first,
                summaries = reloaded.second
            )
            onComplete(success)
        }
    }

    fun setSingleRuleStatus(
        context: Context,
        entry: ComponentRuleEntry,
        pendingStatus: String,
        onComplete: (success: Boolean) -> Unit
    ) {
        val current = _uiState.value ?: return
        if (current.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val (success, reloaded) = withContext(Dispatchers.IO) {
                val ok = RulesController.applyComponentStatus(
                    appContext,
                    entry.packageName,
                    entry.componentName,
                    entry.type,
                    pendingStatus
                )
                ok to RulesController.loadGlobalSummaries(appContext)
            }
            _uiState.value = GlobalRulesUiState(
                isLoading = false,
                isMutating = false,
                privilege = reloaded.first,
                summaries = reloaded.second
            )
            onComplete(success)
        }
    }

    fun resetPackageComponents(
        context: Context,
        packageName: String,
        onComplete: (success: Boolean) -> Unit
    ) {
        val current = _uiState.value ?: return
        if (current.isMutating) {
            onComplete(false)
            return
        }
        val appContext = context.applicationContext
        _uiState.value = current.copy(isMutating = true)
        viewModelScope.launch {
            val (success, reloaded) = withContext(Dispatchers.IO) {
                val ok = RulesController.resetAllComponents(appContext, packageName)
                ok to RulesController.loadGlobalSummaries(appContext)
            }
            _uiState.value = GlobalRulesUiState(
                isLoading = false,
                isMutating = false,
                privilege = reloaded.first,
                summaries = reloaded.second
            )
            onComplete(success)
        }
    }
}
