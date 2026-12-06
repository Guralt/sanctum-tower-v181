package com.sanctum.tower.ui.rules

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.databinding.FragmentRulesBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.rules.ComponentRule
import com.sanctum.tower.rules.GlobalPackageRuleSummary
import com.sanctum.tower.rules.RulesController
import com.sanctum.tower.ui.details.ComponentRuleEntry
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI

class RulesFragment : MainFragment() {

    private val viewModel: RulesViewModel by viewModels()

    private var _binding: FragmentRulesBinding? = null
    private val binding get() = _binding!!

    private lateinit var rulesAdapter: RulesAdapter
    private var currentQuery: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentRulesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rulesRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.rulesRecyclerView.applyBottomDockPadding()

        if (HTarget.S) {
            binding.rulesGlobalHeaderCard.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.rulesSearchBar.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.rulesEmptyText.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.rulesProgress.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.rulesRecyclerView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        }

        rulesAdapter = RulesAdapter(
            onAppClick = ::handleAppClick,
            onResetClick = ::confirmResetPackage,
            onRuleSwitchToggle = ::handleRuleSwitchToggle,
            onRuleRowClick = ::showRuleMethodDialog,
            onRuleDeleteClick = ::executeDeleteSingleRule
        )

        binding.rulesRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = rulesAdapter
        }

        binding.rulesSearchClear.setOnClickListener {
            binding.rulesSearchInput.setText("")
        }
        binding.rulesSearchInput.doAfterTextChanged { editable ->
            val next = editable?.toString().orEmpty()
            binding.rulesSearchClear.isVisible = next.isNotEmpty()
            if (currentQuery != next) {
                currentQuery = next
                viewModel.uiState.value?.let { renderState(it) }
            }
        }

        binding.btnReapplyAllRules.setOnClickListener {
            if (!isAdded) return@setOnClickListener
            viewModel.reapplyAllRules(requireContext()) { failures ->
                if (!isAdded) return@reapplyAllRules
                if (failures != 0) {
                    HUI.showToast(R.string.rule_reapply_failed, getString(R.string.title_rules))
                }
            }
        }

        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            renderState(state)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.loadRules(requireContext())
    }

    private fun renderState(state: GlobalRulesUiState) {
        val b = _binding ?: return
        val totalRules = state.summaries.sumOf { it.totalRules }
        b.rulesGlobalSummary.text = getString(
            R.string.rule_global_header_summary,
            state.summaries.size,
            totalRules
        )

        b.rulesGlobalBackend.text = when {
            state.privilege.canUseIfw -> getString(R.string.rule_tier_root_ifw)
            state.privilege.canUsePm -> getString(R.string.rule_tier_pm_only)
            else -> getString(R.string.rule_tier_readonly)
        }

        val canModify = state.privilege.canModifyComponents
        val canReset = canModify && !state.isMutating
        val canReapply = canReset && state.summaries.isNotEmpty()
        b.btnReapplyAllRules.isEnabled = canReapply
        b.btnReapplyAllRules.alpha = if (canReapply) 1f else 0.45f

        val trimmed = currentQuery.trim()
        val rows = buildList {
            state.summaries.forEach { summary ->
                val packageMatches = trimmed.isEmpty() ||
                    summary.appLabel.contains(trimmed, ignoreCase = true) ||
                    summary.packageName.contains(trimmed, ignoreCase = true)
                val matchingRules = if (packageMatches) {
                    summary.rules
                } else {
                    summary.rules.filter { rule ->
                        rule.componentName.contains(trimmed, ignoreCase = true) ||
                            rule.simpleName.contains(trimmed, ignoreCase = true) ||
                            rule.type.name.contains(trimmed, ignoreCase = true)
                    }
                }
                if (matchingRules.isEmpty() && !packageMatches) return@forEach

                add(
                    GlobalRuleRow.PackageHeader(
                        summary = summary,
                        canReset = canReset
                    )
                )
                matchingRules.forEach { entry ->
                    val canModifyType = canModify && state.privilege.canModifyType(entry.type)
                    val canEdit = canModifyType && !state.isMutating
                    val reason = if (canModify && !state.privilege.canModifyType(entry.type)) {
                        getString(R.string.rule_requires_root)
                    } else {
                        null
                    }
                    add(
                        GlobalRuleRow.RuleEntryRow(
                            entry = entry,
                            isInstalled = summary.isInstalled,
                            canModifyType = canModifyType,
                            canEdit = canEdit,
                            canDelete = !state.isMutating,
                            unavailableReason = reason
                        )
                    )
                }
            }
        }

        if (state.isLoading && state.summaries.isEmpty()) {
            b.rulesProgress.isVisible = true
            b.rulesRecyclerView.isVisible = false
            b.rulesEmptyText.isVisible = false
        } else {
            b.rulesProgress.isVisible = false
            rulesAdapter.submitList(rows)
            b.rulesRecyclerView.isVisible = rows.isNotEmpty()
            b.rulesEmptyText.text = getString(
                if (trimmed.isEmpty()) R.string.rule_empty_global else R.string.empty_search_results
            )
            b.rulesEmptyText.isVisible = rows.isEmpty()
        }
    }

    private fun handleAppClick(summary: GlobalPackageRuleSummary) {
        if (!isAdded) return
        if (summary.isInstalled) {
            runCatching {
                findNavController().navigate(
                    R.id.nav_details,
                    bundleOf("packageName" to summary.packageName)
                )
            }
        } else {
            confirmResetPackage(summary)
        }
    }

    private fun handleRuleSwitchToggle(entry: ComponentRuleEntry) {
        if (!isAdded) return
        if (entry.isBlocked) {
            executeSingleRuleChange(entry, ComponentRule.COMPONENT_TO_BE_UNBLOCKED)
        } else {
            val privilege = viewModel.uiState.value?.privilege ?: RulesController.resolvePrivilege()
            val pending = RulesController.defaultBlockPendingStatus(privilege, entry.type)
            confirmBlockSingleRule(entry, pending)
        }
    }

    private fun showRuleMethodDialog(entry: ComponentRuleEntry) {
        if (!isAdded) return
        val privilege = viewModel.uiState.value?.privilege ?: RulesController.resolvePrivilege()
        if (!privilege.canModifyType(entry.type)) return

        val options = mutableListOf<Pair<String, String>>()
        options += getString(R.string.rule_method_default) to ComponentRule.COMPONENT_TO_BE_UNBLOCKED
        if (privilege.canUseIfw && entry.type != ComponentRule.Type.PROVIDER) {
            options += getString(R.string.rule_method_ifw) to ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW
        }
        if (privilege.canUsePm) {
            options += getString(R.string.rule_method_pm) to ComponentRule.COMPONENT_TO_BE_BLOCKED
            options += getString(R.string.rule_method_enable) to ComponentRule.COMPONENT_TO_BE_ENABLED
        }

        val currentPending = when (entry.ruleStatus) {
            ComponentRule.COMPONENT_BLOCKED_IFW -> ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW
            ComponentRule.COMPONENT_BLOCKED -> ComponentRule.COMPONENT_TO_BE_BLOCKED
            ComponentRule.COMPONENT_ENABLED -> ComponentRule.COMPONENT_TO_BE_ENABLED
            else -> ComponentRule.COMPONENT_TO_BE_UNBLOCKED
        }
        val checkedIdx = options.indexOfFirst { it.second == currentPending }.coerceAtLeast(0)
        val labels = options.map { it.first }.toTypedArray()

        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(getString(R.string.rule_method_dialog_title, entry.simpleName))
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                dialog.dismiss()
                val chosenStatus = options[which].second
                if (chosenStatus == currentPending) return@setSingleChoiceItems
                if (chosenStatus == ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW ||
                    chosenStatus == ComponentRule.COMPONENT_TO_BE_BLOCKED
                ) {
                    confirmBlockSingleRule(entry, chosenStatus)
                } else {
                    executeSingleRuleChange(entry, chosenStatus)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmBlockSingleRule(entry: ComponentRuleEntry, pendingStatus: String) {
        if (!isAdded) return
        val methodLabel = if (pendingStatus == ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW) {
            getString(R.string.rule_method_ifw)
        } else {
            getString(R.string.rule_method_pm)
        }
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.rule_block_confirm_title)
            .setMessage(
                getString(
                    R.string.rule_block_confirm_message,
                    entry.simpleName,
                    entry.componentName,
                    methodLabel
                )
            )
            .setPositiveButton(android.R.string.ok) { _, _ ->
                executeSingleRuleChange(entry, pendingStatus)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeSingleRuleChange(entry: ComponentRuleEntry, pendingStatus: String) {
        if (!isAdded) return
        viewModel.setSingleRuleStatus(requireContext(), entry, pendingStatus) { success ->
            if (!isAdded) return@setSingleRuleStatus
            if (!success) {
                HUI.showToast(R.string.rule_apply_failed, entry.simpleName)
            }
        }
    }

    private fun executeDeleteSingleRule(entry: ComponentRuleEntry) {
        if (!isAdded) return
        viewModel.deleteSingleRule(requireContext(), entry) { success ->
            if (!isAdded) return@deleteSingleRule
            if (!success) {
                HUI.showToast(R.string.rule_delete_failed, entry.simpleName)
            }
        }
    }

    private fun confirmResetPackage(summary: GlobalPackageRuleSummary) {
        if (!isAdded) return
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.rule_reset_confirm_title)
            .setMessage(getString(R.string.rule_reset_confirm_message, summary.appLabel))
            .setPositiveButton(R.string.action_reset) { _, _ ->
                viewModel.resetPackageComponents(requireContext(), summary.packageName) { success ->
                    if (!isAdded) return@resetPackageComponents
                    if (!success) {
                        HUI.showToast(R.string.rule_reset_failed, summary.appLabel)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        _binding?.rulesRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
