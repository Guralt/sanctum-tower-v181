package com.sanctum.tower.ui.details

import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.sanctum.tower.R
import com.sanctum.tower.apk.ApkBackup
import com.sanctum.tower.app.DirtyDataUpdater
import com.sanctum.tower.databinding.DialogAppopHeaderBinding
import com.sanctum.tower.databinding.FragmentAppDetailsBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.permission.AppOpEntry
import com.sanctum.tower.permission.AppOpMode
import com.sanctum.tower.rules.ComponentRule
import com.sanctum.tower.rules.RulesController
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.usage.UsageFormatters
import com.sanctum.tower.usage.TimeInterval
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HShizuku
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

class AppDetailsFragment : MainFragment() {

    private val viewModel: AppDetailsViewModel by viewModels()

    private var _binding: FragmentAppDetailsBinding? = null
    private val binding get() = _binding!!

    private lateinit var componentAdapter: ComponentAdapter
    private lateinit var declaredPermissionAdapter: DeclaredPermissionAdapter
    private lateinit var usesPermissionsAdapter: UsesPermissionsAdapter
    private lateinit var appOpsAdapter: AppOpsAdapter
    private lateinit var appRulesAdapter: AppRulesAdapter
    private lateinit var appUsageAdapter: AppUsageAdapter
    private lateinit var signatureAdapter: SignatureAdapter

    private var targetPackage: String? = null
    private var lastSelectedTab = TAB_ACTIVITIES
    private var currentSearchQuery: String = ""
    private var usagePermissionDialogShown = false
    private var awaitingExternalUninstall = false

    private val backupApkLauncher =
        registerForActivityResult(CreateDocument("application/octet-stream")) { uri ->
            val pkg = targetPackage ?: return@registerForActivityResult
            if (uri == null || !isAdded) return@registerForActivityResult
            ApkBackup.backupApk(requireActivity(), pkg, uri)
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppDetailsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.detailsRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.detailsRecyclerView.applyBottomDockPadding()

        if (HTarget.S) {
            binding.headerCard.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.detailsTabs.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.detailsProgress.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.detailsEmptyText.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.detailsRecyclerView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        }

        componentAdapter = ComponentAdapter(
            onComponentSwitchToggle = ::handleComponentSwitchToggle,
            onComponentRowClick = ::showComponentMethodDialog
        )
        declaredPermissionAdapter = DeclaredPermissionAdapter()
        usesPermissionsAdapter = UsesPermissionsAdapter(
            onPermissionToggleRequested = ::handlePermissionToggleRequest
        )
        appOpsAdapter = AppOpsAdapter(
            onAppOpSwitchToggle = ::handleAppOpSwitchToggle,
            onAppOpRowClick = ::showAppOpModeDialog
        )
        appRulesAdapter = AppRulesAdapter(
            onResetAllClick = ::confirmResetAllComponents,
            onReapplyClick = ::executeReapplyPackageRules,
            onRuleSwitchToggle = ::handleRuleEntrySwitchToggle,
            onRuleRowClick = ::showRuleEntryMethodDialog,
            onRuleDeleteClick = ::executeDeleteRuleEntry
        )
        appUsageAdapter = AppUsageAdapter(
            onIntervalSelected = ::handleUsageIntervalSelected,
            onGrantAccessClick = {
                if (isAdded) {
                    UsageFormatters.showUsageAccessDialog(requireActivity())
                }
            }
        )
        signatureAdapter = SignatureAdapter()

        binding.detailsRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = componentAdapter
        }

        binding.detailsSearchClear.setOnClickListener {
            binding.detailsSearchInput.setText("")
        }
        binding.detailsSearchInput.doAfterTextChanged { editable ->
            val next = editable?.toString().orEmpty()
            binding.detailsSearchClear.isVisible = next.isNotEmpty()
            if (currentSearchQuery != next) {
                currentSearchQuery = next
                refreshCurrentTab()
            }
        }

        targetPackage = arguments?.getString("packageName")
        val pkg = targetPackage
        if (pkg.isNullOrEmpty()) {
            HUI.showToast(R.string.app_not_installed)
            runCatching { findNavController().navigateUp() }
            return
        }

        observeViewModel()
        viewModel.loadAppDetails(requireContext(), pkg)
    }

    override fun onResume() {
        super.onResume()
        val pkg = targetPackage
        if (isAdded && awaitingExternalUninstall && pkg != null) {
            awaitingExternalUninstall = false
            if (HPackages.isAppUninstalled(pkg)) {
                DirtyDataUpdater.update(requireContext().applicationContext)
                AppsViewModel.invalidateCache()
                runCatching { findNavController().navigateUp() }
                return
            }
        }
        if (isAdded) {
            viewModel.refreshUsageIfPermissionChanged(requireContext())
            viewModel.refreshUninstallCapability(requireContext())
        }
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                HShizuku.readinessVersion.collect {
                    if (isAdded) {
                        viewModel.refreshUninstallCapability(requireContext())
                    }
                }
            }
        }
        viewModel.state.observe(viewLifecycleOwner) { state ->
            val b = _binding ?: return@observe
            when (state) {
                is AppDetailsState.Loading -> {
                    b.detailsProgress.isVisible = true
                    b.detailsRecyclerView.isVisible = false
                    b.detailsEmptyText.isVisible = false
                }

                is AppDetailsState.Error -> {
                    b.detailsProgress.isVisible = false
                    HUI.showToast(state.message)
                    runCatching { findNavController().navigateUp() }
                }

                is AppDetailsState.Success -> {
                    b.detailsProgress.isVisible = false
                    b.detailsRecyclerView.isVisible = true
                    bindData(state.data)
                }
            }
        }

        viewModel.scanState.observe(viewLifecycleOwner) { scanState ->
            val b = _binding ?: return@observe
            val tabLayout = b.detailsTabs
            if (tabLayout.tabCount > TAB_TRACKERS) {
                tabLayout.getTabAt(TAB_TRACKERS)?.text = when (scanState) {
                    is TrackerScanState.Ready -> "${getString(R.string.tab_trackers_libraries)} (${scanState.report.trackers.size})"
                    else -> getString(R.string.tab_trackers_libraries)
                }
            }
            if (lastSelectedTab == TAB_TRACKERS && viewModel.state.value is AppDetailsState.Success) {
                renderTrackersTab(scanState)
            }
        }

        viewModel.permissionOpsState.observe(viewLifecycleOwner) { permState ->
            val b = _binding ?: return@observe
            val tabLayout = b.detailsTabs
            if (tabLayout.tabCount > TAB_APP_OPS) {
                tabLayout.getTabAt(TAB_APP_OPS)?.text = when (permState) {
                    is PermissionOpsState.Ready -> "${getString(R.string.tab_app_ops)} (${permState.appOps.size})"
                    is PermissionOpsState.Loading -> getString(R.string.tab_app_ops)
                }
            }
            val data = (viewModel.state.value as? AppDetailsState.Success)?.data ?: return@observe
            when (lastSelectedTab) {
                TAB_USES_PERMISSIONS -> renderUsesPermissionsTab(data.permissions, permState)
                TAB_APP_OPS -> renderAppOpsTab(permState)
            }
        }

        viewModel.rulesState.observe(viewLifecycleOwner) { rulesState ->
            val b = _binding ?: return@observe
            val tabLayout = b.detailsTabs
            if (tabLayout.tabCount > TAB_RULES) {
                tabLayout.getTabAt(TAB_RULES)?.text = "${getString(R.string.tab_rules)} (${rulesState.rules.size})"
            }
            val canAct = !rulesState.isSelfPackage && rulesState.privilege.canModifyComponents
            b.btnResetComponents.apply {
                isVisible = !rulesState.isSelfPackage
                isEnabled = canAct && !rulesState.isMutating
                alpha = if (canAct) 1f else 0.45f
            }
            val data = (viewModel.state.value as? AppDetailsState.Success)?.data ?: return@observe
            when (lastSelectedTab) {
                TAB_ACTIVITIES -> renderComponentTab(data.activities, rulesState)
                TAB_RECEIVERS -> renderComponentTab(data.receivers, rulesState)
                TAB_SERVICES -> renderComponentTab(data.services, rulesState)
                TAB_PROVIDERS -> renderComponentTab(data.providers, rulesState)
                TAB_RULES -> renderRulesTab(rulesState)
            }
        }

        viewModel.usageState.observe(viewLifecycleOwner) { usageState ->
            if (lastSelectedTab == TAB_USAGE && viewModel.state.value is AppDetailsState.Success) {
                renderUsageTab(usageState)
            }
        }
    }

    private fun bindData(data: AppDetailsData) {
        val b = _binding ?: return
        val header = data.header

        // App Icon & Labels
        b.appIcon.setImageDrawable(header.icon)
        b.appTitle.text = header.label
        b.packageName.text = header.packageName
        b.packageName.setOnClickListener {
            HUI.copyText(header.packageName)
            HUI.showToast(R.string.msg_text_copied, header.packageName)
        }

        val version = header.versionName ?: ""
        b.versionText.text = if (version.isNotEmpty()) "v$version (${header.versionCode})" else "Code: ${header.versionCode}"

        // Badges
        b.badgeStatus.apply {
            text = header.frozenModeDesc
            if (header.isFrozen) {
                setTextColor(context.getColor(R.color.color_sanctum_halo))
            } else {
                setTextColor(context.getColor(R.color.md_theme_onSurfaceVariant))
            }
        }

        b.badgeType.apply {
            text = if (header.isSystemApp) context.getString(R.string.status_system) else context.getString(R.string.status_user)
        }

        b.badgeSdk.text = getString(R.string.label_target_sdk, header.targetSdk, header.minSdk)
        b.badgeUid.text = getString(R.string.label_uid, header.uid)
        b.badgeSplit.apply {
            isVisible = header.splitCount > 0
            if (header.splitCount > 0) {
                text = getString(R.string.label_split_apks, header.splitCount)
            }
        }

        // Timestamps
        val dateFormat = SimpleDateFormat.getDateInstance(SimpleDateFormat.MEDIUM, Locale.getDefault())
        val installStr = dateFormat.format(header.firstInstallTime)
        val updateStr = dateFormat.format(header.lastUpdateTime)
        b.timestampsText.text = "Installed: $installStr  •  Updated: $updateStr"

        // Freeze / Unfreeze Action Button
        b.btnToggleFreeze.apply {
            isEnabled = true
            if (header.isFrozen) {
                text = context.getString(R.string.action_unfreeze)
                setIconResource(R.drawable.ic_round_unfrozen)
            } else {
                text = context.getString(R.string.action_freeze)
                setIconResource(R.drawable.ic_round_frozen)
            }
            setOnClickListener {
                if (!isAdded) return@setOnClickListener
                isEnabled = false
                viewModel.toggleFreeze(requireContext()) { success ->
                    if (!isAdded) return@toggleFreeze
                    _binding?.btnToggleFreeze?.isEnabled = true
                    if (!success) {
                        HUI.showToast(R.string.operation_failed, header.label)
                    }
                }
            }
        }

        // Launch Action Button
        b.btnLaunch.apply {
            isEnabled = header.isLaunchable
            setOnClickListener {
                if (!isAdded) return@setOnClickListener
                val launchIntent = requireContext().packageManager.getLaunchIntentForPackage(header.packageName)
                if (launchIntent != null) {
                    runCatching { startActivity(launchIntent) }
                        .onFailure { HUI.showToast(R.string.activity_not_found) }
                } else {
                    HUI.showToast(R.string.activity_not_found)
                }
            }
        }

        // Backup APK Action Button
        b.btnBackupApk.setOnClickListener {
            if (!isAdded) return@setOnClickListener
            val suggestedName = ApkBackup.getSuggestedFileName(requireContext(), header.packageName)
            backupApkLauncher.launch(suggestedName)
        }

        // System Settings Action Button
        b.btnSystemDetails.setOnClickListener {
            HUI.startActivity(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, HPackages.packageUri(header.packageName))
        }

        // Uninstall / Reinstall Action Buttons
        b.btnUninstall.apply {
            isVisible = !header.isSelfPackage && !header.isUninstalled
            isEnabled = header.canUninstall
            alpha = if (header.canUninstall) 1f else 0.45f
            setOnClickListener {
                confirmUninstallApp(header)
            }
        }
        b.btnReinstall.apply {
            isVisible = !header.isSelfPackage && header.isUninstalled
            isEnabled = header.canReinstall
            alpha = if (header.canReinstall) 1f else 0.45f
            setOnClickListener {
                executeReinstallApp(header)
            }
        }
        b.uninstallUnavailableReason.apply {
            val reason = if (header.isUninstalled) {
                header.reinstallUnavailableReason
            } else {
                header.uninstallUnavailableReason
            }
            val blocked = if (header.isUninstalled) !header.canReinstall else !header.canUninstall
            isVisible = !header.isSelfPackage && blocked && !reason.isNullOrBlank()
            text = reason.orEmpty()
        }

        // Reset All Components Recovery Button
        b.btnResetComponents.setOnClickListener {
            confirmResetAllComponents()
        }

        // Setup Tabs
        setupTabs(data)
    }

    private fun setupTabs(data: AppDetailsData) {
        val tabLayout = binding.detailsTabs
        val appOpsTabTitle = when (val permState = viewModel.permissionOpsState.value) {
            is PermissionOpsState.Ready -> "${getString(R.string.tab_app_ops)} (${permState.appOps.size})"
            else -> getString(R.string.tab_app_ops)
        }
        val rulesTabTitle = "${getString(R.string.tab_rules)} (${viewModel.rulesState.value?.rules?.size ?: 0})"
        val scanTabTitle = when (val scan = viewModel.scanState.value) {
            is TrackerScanState.Ready -> "${getString(R.string.tab_trackers_libraries)} (${scan.report.trackers.size})"
            else -> getString(R.string.tab_trackers_libraries)
        }

        val titles = listOf(
            "${getString(R.string.tab_activities)} (${data.activities.size})",
            "${getString(R.string.tab_receivers)} (${data.receivers.size})",
            "${getString(R.string.tab_services)} (${data.services.size})",
            "${getString(R.string.tab_providers)} (${data.providers.size})",
            "${getString(R.string.tab_permissions)} (${data.declaredPermissions.size})",
            "${getString(R.string.tab_uses_permissions)} (${data.permissions.size})",
            appOpsTabTitle,
            rulesTabTitle,
            getString(R.string.tab_usage),
            "${getString(R.string.tab_signatures)} (${data.signatures.size})",
            getString(R.string.tab_manifest),
            scanTabTitle
        )

        tabLayout.clearOnTabSelectedListeners()
        if (tabLayout.tabCount == titles.size) {
            titles.forEachIndexed { index, title ->
                tabLayout.getTabAt(index)?.text = title
            }
        } else {
            tabLayout.removeAllTabs()
            titles.forEach { title ->
                tabLayout.addTab(tabLayout.newTab().setText(title))
            }
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                tab?.position?.let {
                    lastSelectedTab = it
                    val currentData = (viewModel.state.value as? AppDetailsState.Success)?.data ?: data
                    updateTabContent(it, currentData)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        // Restore tab or default to first
        val targetTab = if (lastSelectedTab in 0 until tabLayout.tabCount) lastSelectedTab else TAB_ACTIVITIES
        if (tabLayout.selectedTabPosition != targetTab) {
            tabLayout.getTabAt(targetTab)?.select()
        }
        updateTabContent(targetTab, data)
    }

    private fun refreshCurrentTab() {
        val data = (viewModel.state.value as? AppDetailsState.Success)?.data ?: return
        updateTabContent(lastSelectedTab, data)
    }

    private fun updateTabContent(position: Int, data: AppDetailsData) {
        val b = _binding ?: return
        val recyclerView = b.detailsRecyclerView
        val emptyText = b.detailsEmptyText
        val trimmed = currentSearchQuery.trim()
        val rulesState = viewModel.rulesState.value ?: ComponentRulesState()

        b.detailsSearchBar.isVisible = position != TAB_USAGE

        if (position != TAB_TRACKERS && position != TAB_APP_OPS && position != TAB_USAGE) {
            b.detailsProgress.isVisible = false
            emptyText.text = getString(
                if (trimmed.isEmpty()) R.string.empty_items else R.string.empty_search_results
            )
            recyclerView.isVisible = true
        }

        when (position) {
            TAB_ACTIVITIES -> renderComponentTab(data.activities, rulesState)

            TAB_RECEIVERS -> renderComponentTab(data.receivers, rulesState)

            TAB_SERVICES -> renderComponentTab(data.services, rulesState)

            TAB_PROVIDERS -> renderComponentTab(data.providers, rulesState)

            TAB_PERMISSIONS -> {
                val filtered = if (trimmed.isEmpty()) {
                    data.declaredPermissions
                } else {
                    data.declaredPermissions.filter { perm ->
                        perm.name.contains(trimmed, ignoreCase = true) ||
                            perm.simpleName.contains(trimmed, ignoreCase = true) ||
                            (perm.group?.contains(trimmed, ignoreCase = true) == true) ||
                            perm.protectionLevelString.contains(trimmed, ignoreCase = true) ||
                            (perm.description?.contains(trimmed, ignoreCase = true) == true)
                    }
                }
                declaredPermissionAdapter.submitList(filtered)
                recyclerView.adapter = declaredPermissionAdapter
                emptyText.text = getString(
                    if (trimmed.isEmpty()) R.string.perm_empty_declared else R.string.empty_search_results
                )
                emptyText.isVisible = filtered.isEmpty()
            }

            TAB_USES_PERMISSIONS -> {
                renderUsesPermissionsTab(
                    data.permissions,
                    viewModel.permissionOpsState.value ?: PermissionOpsState.Loading
                )
            }

            TAB_APP_OPS -> {
                renderAppOpsTab(
                    viewModel.permissionOpsState.value ?: PermissionOpsState.Loading
                )
            }

            TAB_RULES -> {
                renderRulesTab(rulesState)
            }

            TAB_USAGE -> {
                renderUsageTab(viewModel.usageState.value ?: AppUsageState.Loading)
            }

            TAB_SIGNATURES -> {
                signatureAdapter.submitData(
                    context = requireContext(),
                    schemes = data.signatureSchemes,
                    certificates = data.signatures,
                    query = trimmed
                )
                if (recyclerView.adapter !== signatureAdapter) {
                    recyclerView.adapter = signatureAdapter
                }
                emptyText.isVisible = false
            }

            TAB_MANIFEST -> {
                recyclerView.adapter = ManifestAdapter(data.manifestSummary, trimmed)
                emptyText.isVisible = false
            }

            TAB_TRACKERS -> {
                renderTrackersTab(viewModel.scanState.value ?: TrackerScanState.Scanning)
            }
        }
    }

    private fun renderComponentTab(list: List<ComponentEntry>, rulesState: ComponentRulesState) {
        val b = _binding ?: return
        b.detailsProgress.isVisible = false
        b.detailsEmptyText.isVisible = false
        componentAdapter.submitData(
            context = requireContext(),
            entries = list,
            rulesState = rulesState,
            query = currentSearchQuery
        )
        if (b.detailsRecyclerView.adapter !== componentAdapter) {
            b.detailsRecyclerView.adapter = componentAdapter
        }
        b.detailsRecyclerView.isVisible = true
    }

    private fun renderRulesTab(rulesState: ComponentRulesState) {
        val b = _binding ?: return
        b.detailsProgress.isVisible = false
        b.detailsEmptyText.isVisible = false
        appRulesAdapter.submitData(
            context = requireContext(),
            rulesState = rulesState,
            query = currentSearchQuery
        )
        if (b.detailsRecyclerView.adapter !== appRulesAdapter) {
            b.detailsRecyclerView.adapter = appRulesAdapter
        }
        b.detailsRecyclerView.isVisible = true
    }

    private fun renderTrackersTab(scanState: TrackerScanState) {
        val b = _binding ?: return
        when (scanState) {
            is TrackerScanState.Idle,
            is TrackerScanState.Scanning -> {
                b.detailsProgress.isVisible = true
                b.detailsRecyclerView.isVisible = false
                b.detailsEmptyText.isVisible = false
            }

            is TrackerScanState.Ready -> {
                b.detailsProgress.isVisible = false
                val report = scanState.report
                if (report.trackers.isEmpty() && report.nativeLibraries.isEmpty()) {
                    b.detailsRecyclerView.isVisible = false
                    b.detailsEmptyText.text = getString(R.string.scanner_empty_all)
                    b.detailsEmptyText.isVisible = true
                } else {
                    b.detailsEmptyText.isVisible = false
                    b.detailsRecyclerView.adapter = TrackersLibrariesAdapter(
                        context = requireContext(),
                        report = report,
                        query = currentSearchQuery
                    )
                    b.detailsRecyclerView.isVisible = true
                }
            }
        }
    }

    private fun renderUsesPermissionsTab(
        permissions: List<PermissionEntry>,
        permState: PermissionOpsState
    ) {
        val b = _binding ?: return
        b.detailsProgress.isVisible = false
        b.detailsEmptyText.isVisible = false
        usesPermissionsAdapter.submitData(
            context = requireContext(),
            permissions = permissions,
            state = permState,
            query = currentSearchQuery
        )
        if (b.detailsRecyclerView.adapter !== usesPermissionsAdapter) {
            b.detailsRecyclerView.adapter = usesPermissionsAdapter
        }
        b.detailsRecyclerView.isVisible = true
    }

    private fun renderAppOpsTab(permState: PermissionOpsState) {
        val b = _binding ?: return
        when (permState) {
            is PermissionOpsState.Loading -> {
                b.detailsProgress.isVisible = true
                b.detailsRecyclerView.isVisible = false
                b.detailsEmptyText.isVisible = false
            }

            is PermissionOpsState.Ready -> {
                b.detailsProgress.isVisible = false
                b.detailsEmptyText.isVisible = false
                appOpsAdapter.submitData(requireContext(), permState, currentSearchQuery)
                if (b.detailsRecyclerView.adapter !== appOpsAdapter) {
                    b.detailsRecyclerView.adapter = appOpsAdapter
                }
                b.detailsRecyclerView.isVisible = true
            }
        }
    }

    private fun renderUsageTab(usageState: AppUsageState) {
        val b = _binding ?: return
        when (usageState) {
            is AppUsageState.Loading -> {
                b.detailsProgress.isVisible = true
                b.detailsRecyclerView.isVisible = false
                b.detailsEmptyText.isVisible = false
            }

            is AppUsageState.Ready -> {
                b.detailsProgress.isVisible = false
                b.detailsEmptyText.isVisible = false
                appUsageAdapter.submitData(usageState)
                if (b.detailsRecyclerView.adapter !== appUsageAdapter) {
                    b.detailsRecyclerView.adapter = appUsageAdapter
                }
                b.detailsRecyclerView.isVisible = true
                if (!usageState.hasUsageAccess && !usagePermissionDialogShown && isAdded) {
                    usagePermissionDialogShown = true
                    UsageFormatters.showUsageAccessDialog(requireActivity())
                }
            }
        }
    }

    private fun handleUsageIntervalSelected(intervalType: TimeInterval.IntervalType) {
        if (!isAdded) return
        viewModel.setUsageInterval(requireContext(), intervalType)
    }

    private fun handlePermissionToggleRequest(entry: PermissionEntry, currentAllowed: Boolean) {
        if (!isAdded) return
        val targetGranted = !currentAllowed
        if (entry.isDangerous) {
            val titleRes = if (targetGranted) {
                R.string.perm_dangerous_confirm_title_grant
            } else {
                R.string.perm_dangerous_confirm_title_revoke
            }
            val positiveRes = if (targetGranted) R.string.action_grant else R.string.action_revoke
            MaterialAlertDialogBuilder(requireActivity())
                .setTitle(titleRes)
                .setMessage(getString(R.string.perm_dangerous_confirm_message, entry.simpleName, entry.name))
                .setPositiveButton(positiveRes) { _, _ ->
                    executePermissionToggle(entry, targetGranted)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            executePermissionToggle(entry, targetGranted)
        }
    }

    private fun executePermissionToggle(entry: PermissionEntry, targetGranted: Boolean) {
        if (!isAdded) return
        viewModel.toggleUsesPermission(requireContext(), entry, targetGranted) { success ->
            if (!isAdded) return@toggleUsesPermission
            if (!success) {
                HUI.showToast(R.string.msg_permission_update_failed, entry.simpleName)
            }
        }
    }

    private fun handleAppOpSwitchToggle(entry: AppOpEntry, targetMode: AppOpMode) {
        executeAppOpModeChange(entry, targetMode)
    }

    private fun showAppOpModeDialog(entry: AppOpEntry) {
        if (!isAdded) return
        val modes = AppOpMode.entries
        val labels = modes.map { it.getLabel(requireContext()) }.toTypedArray()
        val checkedIndex = modes.indexOf(entry.mode).coerceAtLeast(0)
        val headerBinding = DialogAppopHeaderBinding.inflate(layoutInflater).apply {
            dialogAppopTitle.text = getString(R.string.appop_dialog_title, entry.opCode, entry.cliName)
            dialogAppopName.text = entry.opName
            dialogAppopDescription.text = entry.description
        }
        MaterialAlertDialogBuilder(requireActivity())
            .setCustomTitle(headerBinding.root)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                dialog.dismiss()
                val selectedMode = modes[which]
                if (selectedMode != entry.mode) {
                    executeAppOpModeChange(entry, selectedMode)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeAppOpModeChange(entry: AppOpEntry, targetMode: AppOpMode) {
        if (!isAdded) return
        viewModel.setAppOpMode(requireContext(), entry, targetMode) { success ->
            if (!isAdded) return@setAppOpMode
            if (!success) {
                HUI.showToast(R.string.msg_permission_update_failed, entry.cliName)
            }
        }
    }

    private fun handleComponentSwitchToggle(entry: ComponentEntry) {
        if (!isAdded) return
        val ruleType = entry.type.toRuleType()
        if (entry.isBlocked) {
            executeComponentRuleChange(entry.name, ruleType, ComponentRule.COMPONENT_TO_BE_UNBLOCKED)
        } else {
            val privilege = viewModel.rulesState.value?.privilege ?: RulesController.resolvePrivilege()
            val pendingStatus = RulesController.defaultBlockPendingStatus(privilege, ruleType)
            confirmBlockComponent(entry.name, entry.simpleName, ruleType, pendingStatus)
        }
    }

    private fun handleRuleEntrySwitchToggle(entry: ComponentRuleEntry) {
        if (!isAdded) return
        if (entry.isBlocked) {
            executeComponentRuleChange(entry.componentName, entry.type, ComponentRule.COMPONENT_TO_BE_UNBLOCKED)
        } else {
            val privilege = viewModel.rulesState.value?.privilege ?: RulesController.resolvePrivilege()
            val pendingStatus = RulesController.defaultBlockPendingStatus(privilege, entry.type)
            confirmBlockComponent(entry.componentName, entry.simpleName, entry.type, pendingStatus)
        }
    }

    private fun showComponentMethodDialog(entry: ComponentEntry) {
        val currentStatus = when {
            entry.isIfwBlocked -> ComponentRule.COMPONENT_BLOCKED_IFW
            entry.isPmDisabled -> ComponentRule.COMPONENT_BLOCKED
            entry.isForcedEnabled -> ComponentRule.COMPONENT_ENABLED
            else -> ComponentRule.COMPONENT_TO_BE_UNBLOCKED
        }
        showComponentMethodChoicesDialog(
            componentName = entry.name,
            simpleName = entry.simpleName,
            type = entry.type.toRuleType(),
            currentStatus = currentStatus
        )
    }

    private fun showRuleEntryMethodDialog(entry: ComponentRuleEntry) {
        showComponentMethodChoicesDialog(
            componentName = entry.componentName,
            simpleName = entry.simpleName,
            type = entry.type,
            currentStatus = entry.ruleStatus
        )
    }

    private fun showComponentMethodChoicesDialog(
        componentName: String,
        simpleName: String,
        type: ComponentRule.Type,
        currentStatus: String
    ) {
        if (!isAdded) return
        val privilege = viewModel.rulesState.value?.privilege ?: RulesController.resolvePrivilege()
        if (!privilege.canModifyType(type)) return

        val options = mutableListOf<Pair<String, String>>()
        options += getString(R.string.rule_method_default) to ComponentRule.COMPONENT_TO_BE_UNBLOCKED
        if (privilege.canUseIfw && type != ComponentRule.Type.PROVIDER) {
            options += getString(R.string.rule_method_ifw) to ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW
        }
        if (privilege.canUsePm) {
            options += getString(R.string.rule_method_pm) to ComponentRule.COMPONENT_TO_BE_BLOCKED
            options += getString(R.string.rule_method_enable) to ComponentRule.COMPONENT_TO_BE_ENABLED
        }

        val currentPending = when (currentStatus) {
            ComponentRule.COMPONENT_BLOCKED_IFW -> ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW
            ComponentRule.COMPONENT_BLOCKED -> ComponentRule.COMPONENT_TO_BE_BLOCKED
            ComponentRule.COMPONENT_ENABLED -> ComponentRule.COMPONENT_TO_BE_ENABLED
            else -> ComponentRule.COMPONENT_TO_BE_UNBLOCKED
        }
        val checkedIdx = options.indexOfFirst { it.second == currentPending }.coerceAtLeast(0)
        val labels = options.map { it.first }.toTypedArray()

        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(getString(R.string.rule_method_dialog_title, simpleName))
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                dialog.dismiss()
                val chosenStatus = options[which].second
                if (chosenStatus == currentPending) return@setSingleChoiceItems
                if (chosenStatus == ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW ||
                    chosenStatus == ComponentRule.COMPONENT_TO_BE_BLOCKED
                ) {
                    confirmBlockComponent(componentName, simpleName, type, chosenStatus)
                } else {
                    executeComponentRuleChange(componentName, type, chosenStatus)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmBlockComponent(
        componentName: String,
        simpleName: String,
        type: ComponentRule.Type,
        pendingStatus: String
    ) {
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
                    simpleName,
                    componentName,
                    methodLabel
                )
            )
            .setPositiveButton(android.R.string.ok) { _, _ ->
                executeComponentRuleChange(componentName, type, pendingStatus)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeComponentRuleChange(
        componentName: String,
        type: ComponentRule.Type,
        pendingStatus: String
    ) {
        if (!isAdded) return
        viewModel.setComponentRule(requireContext(), componentName, type, pendingStatus) { success ->
            if (!isAdded) return@setComponentRule
            if (!success) {
                HUI.showToast(R.string.rule_apply_failed, componentName.substringAfterLast('.'))
            }
        }
    }

    private fun executeDeleteRuleEntry(entry: ComponentRuleEntry) {
        if (!isAdded) return
        viewModel.deleteComponentRule(requireContext(), entry.componentName, entry.type) { success ->
            if (!isAdded) return@deleteComponentRule
            if (!success) {
                HUI.showToast(R.string.rule_delete_failed, entry.simpleName)
            }
        }
    }

    private fun confirmResetAllComponents() {
        if (!isAdded) return
        val header = (viewModel.state.value as? AppDetailsState.Success)?.data?.header
        val appLabel = header?.label ?: targetPackage ?: return
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.rule_reset_confirm_title)
            .setMessage(getString(R.string.rule_reset_confirm_message, appLabel))
            .setPositiveButton(R.string.action_reset) { _, _ ->
                viewModel.resetAllComponents(requireContext()) { success ->
                    if (!isAdded) return@resetAllComponents
                    if (!success) {
                        HUI.showToast(R.string.rule_reset_failed, appLabel)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmUninstallApp(header: AppHeaderInfo) {
        if (!isAdded || header.isSelfPackage || !header.canUninstall) return
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.inspector_uninstall_confirm_title)
            .setMessage(getString(R.string.inspector_uninstall_confirm_message, header.label, header.packageName))
            .setPositiveButton(R.string.action_uninstall) { _, _ ->
                if (!isAdded) return@setPositiveButton
                _binding?.btnUninstall?.isEnabled = false
                viewModel.uninstallApp(requireContext()) { outcome ->
                    if (!isAdded) return@uninstallApp
                    when (outcome) {
                        UninstallOutcome.SUCCESS -> {
                            runCatching { findNavController().navigateUp() }
                        }

                        UninstallOutcome.SYSTEM_DIALOG_LAUNCHED -> {
                            awaitingExternalUninstall = true
                            _binding?.btnUninstall?.isEnabled = header.canUninstall
                        }

                        UninstallOutcome.FAILED -> {
                            _binding?.btnUninstall?.isEnabled = header.canUninstall
                            HUI.showToast(R.string.operation_failed, header.label)
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeReinstallApp(header: AppHeaderInfo) {
        if (!isAdded || header.isSelfPackage || !header.isUninstalled || !header.canReinstall) return
        _binding?.btnReinstall?.isEnabled = false
        viewModel.reinstallApp(requireContext()) { success ->
            if (!isAdded) return@reinstallApp
            _binding?.btnReinstall?.isEnabled = true
            if (success) {
                HUI.showToast(R.string.reinstall_success, header.label)
            } else {
                HUI.showToast(R.string.operation_failed, header.label)
            }
        }
    }

    private fun executeReapplyPackageRules() {
        if (!isAdded) return
        val header = (viewModel.state.value as? AppDetailsState.Success)?.data?.header
        val appLabel = header?.label ?: targetPackage ?: return
        viewModel.reapplyPackageRules(requireContext()) { success ->
            if (!isAdded) return@reapplyPackageRules
            if (!success) {
                HUI.showToast(R.string.rule_reapply_failed, appLabel)
            }
        }
    }

    override fun onDestroyView() {
        _binding?.detailsTabs?.clearOnTabSelectedListeners()
        _binding?.detailsRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val TAB_ACTIVITIES = 0
        private const val TAB_RECEIVERS = 1
        private const val TAB_SERVICES = 2
        private const val TAB_PROVIDERS = 3
        private const val TAB_PERMISSIONS = 4
        private const val TAB_USES_PERMISSIONS = 5
        private const val TAB_APP_OPS = 6
        private const val TAB_RULES = 7
        private const val TAB_USAGE = 8
        private const val TAB_SIGNATURES = 9
        private const val TAB_MANIFEST = 10
        private const val TAB_TRACKERS = 11
    }
}
