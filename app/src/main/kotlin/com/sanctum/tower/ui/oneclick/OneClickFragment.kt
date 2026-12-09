package com.sanctum.tower.ui.oneclick

import android.Manifest
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.ScenarioMode
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickForegroundService
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.autoclick.ui.AutoClickPermissionDialog
import com.sanctum.tower.databinding.FragmentOneClickBinding
import com.sanctum.tower.dimmer.DimmerPreferences
import com.sanctum.tower.dimmer.DimmerService
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.marginRelative
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.oneclick.OneClickMacroType
import com.sanctum.tower.oneclick.OneClickPlan
import com.sanctum.tower.oneclick.OneClickResult
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

class OneClickFragment : MainFragment(), MenuProvider {

    private val viewModel: OneClickViewModel by viewModels()

    private var _binding: FragmentOneClickBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: OneClickAdapter
    private var refreshCircleView: View? = null
    private var refreshPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var lastSubmittedRows: List<OneClickRow>? = null
    private var skipNextResumeRefresh = false
    private var permissionDialog: AutoClickPermissionDialog? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted && isAdded) {
            AutoClickPermissions.openNotificationSettings(requireContext())
        }
        permissionDialog?.refresh()
    }

    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (viewModel.uiState.value?.isRunning == true) {
                viewModel.cancelMacro()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backPressedCallback)
        _binding = FragmentOneClickBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.oneclickRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.oneclickRecyclerView.applyBottomDockPadding()
        binding.oneclickRefreshHalo.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.oneclickInitialLoading.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }

        if (HTarget.S) {
            binding.oneclickRefreshHalo.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.oneclickInitialLoading.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.oneclickExecutionOverlay.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.oneclickRecyclerView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        }

        adapter = OneClickAdapter(
            onIncludeSystemToggle = { checked ->
                viewModel.setIncludeSystemApps(checked)
            },
            onMacroRunClick = { macroType ->
                handleMacroRunClick(macroType)
            },
            onAutoClickRunClick = {
                handleAutoClickRunClick()
            },
            onAutoClickOpen = {
                if (isAdded) findNavController().navigate(R.id.nav_auto_click)
            },
            onDimmerRunClick = {
                handleDimmerRunClick()
            },
            onDimmerOpen = {
                if (isAdded) findNavController().navigate(R.id.nav_dimmer_settings)
            },
            onQueryChanged = { query ->
                viewModel.setQuery(query)
            },
            onWhitelistToggle = { entry ->
                viewModel.toggleWhitelist(entry)
            },
            onShowAllWhitelistToggle = {
                viewModel.toggleShowAllWhitelistApps()
            }
        )

        binding.oneclickRecyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            adapter = this@OneClickFragment.adapter
        }

        binding.oneclickRefresh.apply {
            setColorSchemeColors(Color.TRANSPARENT)
            setProgressBackgroundColorSchemeColor(Color.TRANSPARENT)
            refreshCircleView = (0 until childCount)
                .map { getChildAt(it) }
                .firstOrNull { it !== binding.oneclickRecyclerView }
                ?.apply {
                    alpha = 0f
                    elevation = 0f
                    outlineProvider = null
                }
            setOnRefreshListener {
                if (viewModel.uiState.value?.isRunning != true) {
                    viewModel.loadSnapshot(requireContext(), forceRefresh = true)
                } else {
                    isRefreshing = false
                }
            }
        }
        refreshPreDrawListener = ViewTreeObserver.OnPreDrawListener {
            syncPullHaloIndicator()
            true
        }.also { listener ->
            binding.oneclickRefresh.viewTreeObserver.addOnPreDrawListener(listener)
        }

        binding.btnOneclickCancel.setOnClickListener {
            viewModel.cancelMacro()
        }

        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            renderState(state)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AutoClickRepository.scenariosFlow
                        .map { scenarios ->
                            Triple(
                                scenarios.size,
                                scenarios.count { it.mode == ScenarioMode.REGULAR },
                                scenarios.count { it.mode == ScenarioMode.SMART }
                            )
                        }
                        .distinctUntilChanged()
                        .collectLatest { (total, regular, smart) ->
                            viewModel.onAutoClickScenariosChanged(total, regular, smart)
                        }
                }
                launch {
                    AutoClickForegroundService.sharedStatusFlow
                        .map { runtimeStatus ->
                            if (runtimeStatus.state == EngineRunState.RUNNING ||
                                runtimeStatus.state == EngineRunState.PAUSED
                            ) {
                                runtimeStatus.scenarioName.ifBlank { getString(R.string.title_auto_click) }
                            } else {
                                null
                            }
                        }
                        .distinctUntilChanged()
                        .collectLatest { runningName ->
                            viewModel.onAutoClickRunningChanged(runningName)
                        }
                }
                launch {
                    DimmerPreferences.configFlow.collectLatest {
                        if (isAdded) viewModel.onDimmerChanged(requireContext())
                    }
                }
                launch {
                    DimmerPreferences.runtimeFlow.collectLatest {
                        if (isAdded) viewModel.onDimmerChanged(requireContext())
                    }
                }
            }
        }
        skipNextResumeRefresh = true
        viewModel.ensureLoaded(requireContext())
    }

    override fun onResume() {
        super.onResume()
        permissionDialog?.refresh()
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
            return
        }
        if (isAdded &&
            viewModel.uiState.value?.hasLoadedOnce == true &&
            viewModel.uiState.value?.isRunning != true
        ) {
            viewModel.refreshVolatileState(requireContext())
        }
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_one_click, menu)
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_refresh) {
            if (isAdded && viewModel.uiState.value?.isRunning != true) {
                viewModel.loadSnapshot(requireContext(), forceRefresh = true)
            }
            return true
        }
        return false
    }

    private fun renderState(state: OneClickUiState) {
        val b = _binding ?: return
        backPressedCallback.isEnabled = state.isRunning

        val isBusy = state.isLoading || state.isRunning
        b.oneclickRefresh.isEnabled = !state.isRunning

        val showInitial = state.isLoading && !state.hasLoadedOnce
        b.oneclickInitialLoading.isVisible = showInitial
        if (!state.isLoading && b.oneclickRefresh.isRefreshing) {
            b.oneclickRefresh.isRefreshing = false
        }
        syncPullHaloIndicator()

        val progress = state.executionProgress
        b.oneclickExecutionOverlay.isVisible = progress != null
        if (progress != null) {
            b.oneclickProgressTitle.text = macroTitle(progress.macroType)
            b.oneclickProgressDetail.text = if (progress.cancelling) {
                getString(R.string.oneclick_cancelling)
            } else {
                getString(
                    R.string.oneclick_running_progress,
                    progress.current,
                    progress.total,
                    progress.currentLabel
                )
            }
            b.btnOneclickCancel.isEnabled = !progress.cancelling
        }

        state.pendingResult?.let { result ->
            viewModel.consumeResult()
            showResultDialog(result)
        }

        if (showInitial) {
            b.oneclickRecyclerView.isVisible = false
            return
        }

        b.oneclickRecyclerView.isVisible = true

        val rows = buildList {
            add(
                OneClickRow.Header(
                    workingModeLabel = state.workingModeLabel.ifEmpty { getString(R.string.mode_default) },
                    whitelistCount = state.whitelistCount,
                    includeSystemApps = state.includeSystemApps,
                    isBusy = isBusy
                )
            )
            add(
                OneClickRow.MacroCard(
                    type = OneClickMacroType.TRIM_CACHES,
                    title = getString(R.string.oneclick_trim_caches_title),
                    description = getString(R.string.oneclick_trim_caches_desc),
                    iconRes = R.drawable.ic_outline_cleaning,
                    eligibleCount = state.trimPlan?.targetCount ?: 0,
                    supported = state.trimCapability.supported,
                    disabledReason = state.trimCapability.disabledReason,
                    isBusy = isBusy
                )
            )
            add(
                OneClickRow.MacroCard(
                    type = OneClickMacroType.FORCE_STOP_BACKGROUND,
                    title = getString(R.string.oneclick_force_stop_title),
                    description = getString(R.string.oneclick_force_stop_desc),
                    iconRes = R.drawable.ic_outline_memory,
                    eligibleCount = state.forceStopPlan?.targetCount ?: 0,
                    supported = state.forceStopCapability.supported,
                    disabledReason = state.forceStopCapability.disabledReason,
                    isBusy = isBusy
                )
            )
            val autoClick = state.autoClickSummary
            add(
                OneClickRow.AutoClickCard(
                    scenarioCount = autoClick.scenarioCount,
                    regularCount = autoClick.regularCount,
                    smartCount = autoClick.smartCount,
                    runningScenarioName = autoClick.runningScenarioName,
                    isBusy = isBusy
                )
            )
            val dimmer = state.dimmerSummary
            add(
                OneClickRow.DimmerControlCard(
                    isActive = dimmer.isActive,
                    intensityPercent = dimmer.intensityPercent,
                    style = dimmer.style,
                    activeMode = dimmer.activeMode,
                    isBusy = isBusy
                )
            )
            add(
                OneClickRow.WhitelistHeader(
                    whitelistCount = state.whitelistCount,
                    isEmpty = state.whitelistEmpty,
                    query = state.query
                )
            )
            state.visibleWhitelistApps.forEach { entry ->
                add(OneClickRow.WhitelistApp(entry = entry, isBusy = isBusy))
            }
            if (state.query.trim().isEmpty() && (state.whitelistHiddenCount > 0 || state.showAllWhitelistApps)) {
                add(
                    OneClickRow.WhitelistShowAll(
                        hiddenCount = state.whitelistHiddenCount,
                        expanded = state.showAllWhitelistApps,
                        isBusy = isBusy
                    )
                )
            }
        }
        if (rows != lastSubmittedRows) {
            lastSubmittedRows = rows
            adapter.submitList(rows)
        }
    }

    private fun handleMacroRunClick(macroType: OneClickMacroType) {
        if (!isAdded) return
        viewModel.prepareFreshPlan(requireContext(), macroType) { plan ->
            if (!isAdded || plan == null) return@prepareFreshPlan
            if (plan.targetCount == 0) {
                HUI.showToast(R.string.oneclick_nothing_to_run)
                return@prepareFreshPlan
            }
            showConfirmMacroDialog(plan)
        }
    }

    private fun handleAutoClickRunClick() {
        if (!isAdded) return
        val ctx = requireContext()
        val runningState = AutoClickForegroundService.sharedStatusFlow.value.state
        val isRunning = AutoClickForegroundService.isServiceActive &&
            (runningState == EngineRunState.RUNNING || runningState == EngineRunState.PAUSED)
        if (isRunning) {
            AutoClickForegroundService.stopOverlay(ctx)
            return
        }
        val scenario = viewModel.resolveQuickLaunchScenario(ctx)
        if (scenario == null) {
            HUI.showToast(R.string.oneclick_autoclick_none_saved)
            findNavController().navigate(R.id.nav_auto_click)
            return
        }
        val perms = AutoClickPermissions.check(ctx)
        if (!perms.gestureApiSupported) {
            HUI.showToast(R.string.autoclick_unsupported_android_version)
            return
        }
        if (!perms.allRequiredGranted) {
            HUI.showToast(R.string.autoclick_perm_must_grant_first)
            showAutoClickPermissionsDialog()
            return
        }
        AutoClickForegroundService.startOverlay(ctx, scenario.id, autoStart = true)
    }

    private fun showAutoClickPermissionsDialog() {
        if (!isAdded) return
        permissionDialog?.dismiss()
        permissionDialog = AutoClickPermissionDialog(
            context = requireActivity(),
            onRequestPostNotifications = {
                if (HTarget.T) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        ).apply { show() }
    }

    private fun handleDimmerRunClick() {
        if (!isAdded) return
        val ctx = requireContext()
        if (DimmerPreferences.runtimeFlow.value.isActive) {
            DimmerService.stop(ctx)
            return
        }
        if (DimmerService.canStartInCurrentMode(ctx)) {
            DimmerService.start(ctx)
        } else {
            HUI.showToast(R.string.dimmer_configure_permissions_first, isLengthLong = true)
            findNavController().navigate(R.id.nav_dimmer_settings)
        }
    }

    private fun showConfirmMacroDialog(plan: OneClickPlan) {
        if (!isAdded) return
        val title = macroTitle(plan.macroType)
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(getString(R.string.oneclick_confirm_title, title))
            .setMessage(
                getString(
                    R.string.oneclick_confirm_message,
                    plan.targetCount,
                    plan.excludedWhitelistCount,
                    plan.excludedCriticalCount,
                    plan.excludedForegroundCount,
                    plan.otherExcludedCount
                )
            )
            .setPositiveButton(R.string.oneclick_run) { _, _ ->
                if (isAdded) {
                    viewModel.runMacro(requireContext(), plan)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showResultDialog(result: OneClickResult) {
        if (!isAdded) return
        val macroName = macroTitle(result.macroType)
        val title = if (result.isCancelled) {
            getString(R.string.oneclick_result_title_cancelled, macroName)
        } else {
            getString(R.string.oneclick_result_title_done, macroName)
        }
        val message = if (result.macroType == OneClickMacroType.TRIM_CACHES && result.freedBytes > 0) {
            getString(
                R.string.oneclick_trim_result_summary,
                formatBytes(result.freedBytes),
                result.succeededCount,
                result.succeededCount,
                result.failedCount,
                result.skippedCount
            )
        } else {
            getString(
                R.string.oneclick_result_summary,
                result.succeededCount,
                result.failedCount,
                result.skippedCount
            )
        }
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f GB", bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes.toDouble() / 1024.0)
        else -> "$bytes B"
    }

    private fun macroTitle(type: OneClickMacroType): String = when (type) {
        OneClickMacroType.TRIM_CACHES -> getString(R.string.oneclick_trim_caches_title)
        OneClickMacroType.FREEZE_NON_WHITELISTED -> getString(R.string.oneclick_freeze_non_whitelisted_title)
        OneClickMacroType.FORCE_STOP_BACKGROUND -> getString(R.string.oneclick_force_stop_title)
    }

    private fun syncPullHaloIndicator() {
        val b = _binding ?: return
        val state = viewModel.uiState.value ?: return
        val isInitial = state.isLoading && !state.hasLoadedOnce
        if (isInitial) {
            if (b.oneclickRefreshHalo.isVisible) b.oneclickRefreshHalo.isVisible = false
            return
        }
        val circle = refreshCircleView
        if (circle != null) {
            if (circle.alpha != 0f) circle.alpha = 0f
            if (circle.elevation != 0f) circle.elevation = 0f
        }
        val isManualRefresh = state.isLoading
        val circleActive = circle != null && circle.visibility == View.VISIBLE && circle.bottom > 0 && circle.scaleX > 0.05f
        when {
            circleActive -> {
                if (!b.oneclickRefreshHalo.isVisible) b.oneclickRefreshHalo.isVisible = true
                val targetY = circle!!.top.toFloat()
                if (b.oneclickRefreshHalo.translationY != targetY) {
                    b.oneclickRefreshHalo.translationY = targetY
                }
                val scale = circle.scaleX.coerceIn(0f, 1f)
                if (b.oneclickRefreshHalo.scaleX != scale) {
                    b.oneclickRefreshHalo.scaleX = scale
                    b.oneclickRefreshHalo.scaleY = scale
                }
            }

            isManualRefresh -> {
                val topOffsetPx = 16f * resources.displayMetrics.density
                if (!b.oneclickRefreshHalo.isVisible) b.oneclickRefreshHalo.isVisible = true
                if (b.oneclickRefreshHalo.translationY != topOffsetPx) {
                    b.oneclickRefreshHalo.translationY = topOffsetPx
                }
                if (b.oneclickRefreshHalo.scaleX != 1f) {
                    b.oneclickRefreshHalo.scaleX = 1f
                    b.oneclickRefreshHalo.scaleY = 1f
                }
            }

            else -> {
                if (b.oneclickRefreshHalo.isVisible) b.oneclickRefreshHalo.isVisible = false
            }
        }
    }

    override fun onDestroyView() {
        permissionDialog?.dismiss()
        permissionDialog = null
        refreshPreDrawListener?.let { listener ->
            _binding?.oneclickRefresh?.viewTreeObserver?.let { observer ->
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
        }
        refreshPreDrawListener = null
        refreshCircleView = null
        lastSubmittedRows = null
        skipNextResumeRefresh = false
        _binding?.oneclickRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
