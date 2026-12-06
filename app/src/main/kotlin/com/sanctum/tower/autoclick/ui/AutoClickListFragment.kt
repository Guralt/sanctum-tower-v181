package com.sanctum.tower.autoclick.ui

import android.Manifest
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.ScenarioMode
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickForegroundService
import com.sanctum.tower.databinding.FragmentAutoClickListBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AutoClickListFragment : MainFragment() {

    private val viewModel: AutoClickViewModel by viewModels()

    private var _binding: FragmentAutoClickListBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: AutoClickListAdapter
    private var permissionDialog: AutoClickPermissionDialog? = null
    private var pendingExportScenarios: List<AutoClickScenario> = emptyList()

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            AutoClickPermissions.openNotificationSettings(requireContext())
        }
        permissionDialog?.refresh()
        refreshPermissionBadge()
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val list = pendingExportScenarios
        pendingExportScenarios = emptyList()
        if (uri != null && list.isNotEmpty() && isAdded) {
            viewModel.exportScenarios(requireContext(), uri, list)
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && isAdded) {
            viewModel.importBackup(requireContext(), uri)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutoClickListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.autoclickListRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.autoclickRecyclerView.applyBottomDockPadding()

        adapter = AutoClickListAdapter(
            onLaunchOverlay = { sc -> launchOverlay(sc) },
            onEdit = { sc -> navigateToEditor(sc) },
            onMoreMenu = { sc, anchor -> showScenarioMenu(sc, anchor) }
        )

        binding.autoclickRecyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            adapter = this@AutoClickListFragment.adapter
        }

        binding.btnAutoclickNew.setOnClickListener { showCreateModeDialog() }
        binding.btnAutoclickGrants.setOnClickListener { showPermissionsDialog() }
        binding.btnAutoclickImport.setOnClickListener {
            importLauncher.launch(arrayOf("application/zip", "application/json", "*/*"))
        }
        binding.btnAutoclickExport.setOnClickListener {
            val all = viewModel.uiState.value.allScenarios
            if (all.isNotEmpty()) {
                pendingExportScenarios = all
                exportLauncher.launch("sanctum-autoclick-backup.zip")
            }
        }

        binding.autoclickSearchInput.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty()
            binding.autoclickSearchClear.isVisible = q.isNotEmpty()
            viewModel.setQuery(q)
        }
        binding.autoclickSearchClear.setOnClickListener {
            binding.autoclickSearchInput.setText("")
        }

        binding.btnFilterAll.setOnClickListener { viewModel.setFilter(AutoClickFilter.ALL) }
        binding.btnFilterRegular.setOnClickListener { viewModel.setFilter(AutoClickFilter.REGULAR) }
        binding.btnFilterSmart.setOnClickListener { viewModel.setFilter(AutoClickFilter.SMART) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collectLatest { st ->
                        renderState(st)
                    }
                }
                launch {
                    viewModel.errorMessages.collectLatest { errRes ->
                        if (isAdded) HUI.showToast(errRes)
                    }
                }
            }
        }

        viewModel.refresh(requireContext())
        refreshPermissionBadge()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh(requireContext())
        refreshPermissionBadge()
        permissionDialog?.refresh()
    }

    private fun renderState(state: AutoClickListUiState) {
        val b = _binding ?: return
        val total = state.allScenarios.size
        val regCount = state.allScenarios.count { it.mode == ScenarioMode.REGULAR }
        val smartCount = state.allScenarios.count { it.mode == ScenarioMode.SMART }
        b.tvAutoclickSummary.text = getString(
            R.string.autoclick_list_header_summary,
            total,
            regCount,
            smartCount
        )
        b.btnAutoclickExport.isEnabled = total > 0
        b.btnAutoclickExport.alpha = if (total > 0) 1f else 0.45f

        updateFilterButtonStyles(state.filter)
        adapter.submitList(state.filteredScenarios)
        b.autoclickEmptyText.isVisible = state.filteredScenarios.isEmpty()
    }

    private fun updateFilterButtonStyles(active: AutoClickFilter) {
        val b = _binding ?: return
        val ctx = requireContext()
        val halo = ctx.getColor(R.color.color_sanctum_halo)
        val muted = ctx.getColor(R.color.md_theme_onSurfaceVariant)
        b.btnFilterAll.setTextColor(if (active == AutoClickFilter.ALL) halo else muted)
        b.btnFilterRegular.setTextColor(if (active == AutoClickFilter.REGULAR) halo else muted)
        b.btnFilterSmart.setTextColor(if (active == AutoClickFilter.SMART) halo else muted)
    }

    private fun refreshPermissionBadge() {
        val b = _binding ?: return
        val perms = AutoClickPermissions.check(requireContext())
        if (!perms.gestureApiSupported) {
            b.tvAutoclickPermBadge.setText(R.string.autoclick_unsupported_android_version)
            b.tvAutoclickPermBadge.setTextColor(requireContext().getColor(R.color.md_theme_error))
        } else if (perms.allRequiredGranted) {
            b.tvAutoclickPermBadge.setText(R.string.autoclick_perm_status_ready)
            b.tvAutoclickPermBadge.setTextColor(requireContext().getColor(R.color.color_sanctum_halo))
        } else {
            b.tvAutoclickPermBadge.text = getString(
                R.string.autoclick_perm_status_missing,
                perms.missingRequiredCount
            )
            b.tvAutoclickPermBadge.setTextColor(requireContext().getColor(R.color.md_theme_error))
        }
    }

    private fun showPermissionsDialog() {
        if (!isAdded) return
        permissionDialog?.dismiss()
        permissionDialog = AutoClickPermissionDialog(
            context = requireActivity(),
            onRequestPostNotifications = {
                if (HTarget.T) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onDismissed = {
                refreshPermissionBadge()
            }
        ).apply { show() }
    }

    private fun showCreateModeDialog() {
        if (!isAdded) return
        val options = arrayOf(
            getString(R.string.autoclick_choose_regular_item),
            getString(R.string.autoclick_choose_smart_item)
        )
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.autoclick_choose_mode_title)
            .setItems(options) { _, which ->
                if (!isAdded) return@setItems
                if (which == 0) {
                    viewModel.createRegularScenario(requireContext()) { created ->
                        if (isAdded) navigateToEditor(created)
                    }
                } else {
                    viewModel.createSmartScenario(requireContext()) { created ->
                        if (isAdded) navigateToEditor(created)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun launchOverlay(scenario: AutoClickScenario) {
        if (!isAdded) return
        AutoClickLog.d("list launch tap scenarioId=${scenario.id} mode=${scenario.mode}")
        val perms = AutoClickPermissions.check(requireContext())
        if (!perms.gestureApiSupported) {
            HUI.showToast(R.string.autoclick_unsupported_android_version)
            return
        }
        if (!perms.allRequiredGranted) {
            AutoClickLog.w("list launch blocked: missing permissions (a11y=${perms.accessibilityGranted}, attachable=${perms.overlayAttachCheck.attachable})")
            HUI.showToast(R.string.autoclick_perm_must_grant_first)
            showPermissionsDialog()
            return
        }
        AutoClickForegroundService.startOverlay(requireContext(), scenario.id, autoStart = false)
    }

    private fun navigateToEditor(scenario: AutoClickScenario) {
        if (!isAdded) return
        val nav = findNavController()
        val args = bundleOf("scenarioId" to scenario.id)
        when (scenario) {
            is AutoClickScenario.RegularScenario -> nav.navigate(R.id.nav_autoclick_regular, args)
            is AutoClickScenario.SmartScenario -> nav.navigate(R.id.nav_autoclick_smart, args)
        }
    }

    private fun showScenarioMenu(scenario: AutoClickScenario, anchor: View) {
        if (!isAdded) return
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, R.string.autoclick_action_rename)
        popup.menu.add(0, 2, 1, R.string.autoclick_action_duplicate)
        popup.menu.add(0, 3, 2, R.string.autoclick_action_export_one)
        popup.menu.add(0, 4, 3, R.string.autoclick_action_delete)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showRenameDialog(scenario)
                2 -> {
                    val copyName = getString(R.string.autoclick_copy_suffix, scenario.name)
                    viewModel.duplicateScenario(requireContext(), scenario.id, copyName)
                }
                3 -> {
                    pendingExportScenarios = listOf(scenario)
                    val safeName = scenario.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    exportLauncher.launch("$safeName.zip")
                }
                4 -> showDeleteConfirmDialog(scenario)
            }
            true
        }
        popup.show()
    }

    private fun showRenameDialog(scenario: AutoClickScenario) {
        if (!isAdded) return
        val ctx = requireActivity()
        val pad = (16f * resources.displayMetrics.density).toInt()
        val til = TextInputLayout(ctx).apply {
            hint = getString(R.string.autoclick_rename_hint)
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = TextInputEditText(ctx).apply {
            setText(scenario.name)
            setSelection(scenario.name.length)
            isSingleLine = true
        }
        til.addView(input)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.autoclick_rename_title)
            .setView(til)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val next = input.text?.toString()?.trim().orEmpty()
                if (next.isNotEmpty() && isAdded) {
                    viewModel.renameScenario(requireContext(), scenario.id, next)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDeleteConfirmDialog(scenario: AutoClickScenario) {
        if (!isAdded) return
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.autoclick_delete_confirm_title)
            .setMessage(getString(R.string.autoclick_delete_confirm_message, scenario.name))
            .setPositiveButton(R.string.autoclick_action_delete) { _, _ ->
                if (isAdded) {
                    viewModel.deleteScenario(requireContext(), scenario.id)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        permissionDialog?.dismiss()
        permissionDialog = null
        _binding?.autoclickRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
