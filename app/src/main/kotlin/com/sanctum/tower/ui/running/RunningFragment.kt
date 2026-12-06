package com.sanctum.tower.ui.running

import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.os.bundleOf
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.FragmentRunningBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.marginRelative
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.running.AppProcessItem
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI

class RunningFragment : MainFragment(), MenuProvider {

    private val viewModel: RunningViewModel by viewModels()

    private var _binding: FragmentRunningBinding? = null
    private val binding get() = _binding!!

    private lateinit var runningAdapter: RunningAdapter
    private var refreshCircleView: View? = null
    private var refreshPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var lastNavTime = 0L

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        _binding = FragmentRunningBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.runningRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.runningRecyclerView.applyBottomDockPadding()
        binding.runningRefreshHalo.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.runningInitialLoading.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }

        if (HTarget.S) {
            binding.runningMemoryCard.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.runningSearchBar.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.runningFilterRow.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.runningRefreshHalo.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.runningInitialLoading.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.runningEmptyText.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.runningRecyclerView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        }

        runningAdapter = RunningAdapter(
            onAppClick = ::handleAppClick,
            onAppLongClick = ::showActionsDialog,
            onActionsClick = ::showActionsDialog
        )

        binding.runningRecyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = LinearLayoutManager(requireContext())
            adapter = runningAdapter
        }

        binding.runningRefresh.apply {
            setColorSchemeColors(Color.TRANSPARENT)
            setProgressBackgroundColorSchemeColor(Color.TRANSPARENT)
            refreshCircleView = (0 until childCount)
                .map { getChildAt(it) }
                .firstOrNull { it !== binding.runningRecyclerView }
                ?.apply {
                    alpha = 0f
                    elevation = 0f
                    outlineProvider = null
                }
            setOnRefreshListener {
                viewModel.loadProcesses(requireContext())
            }
        }
        refreshPreDrawListener = ViewTreeObserver.OnPreDrawListener {
            syncPullHaloIndicator()
            true
        }.also { listener ->
            binding.runningRefresh.viewTreeObserver.addOnPreDrawListener(listener)
        }

        binding.runningSearchClear.setOnClickListener {
            binding.runningSearchInput.setText("")
        }
        binding.runningSearchInput.doAfterTextChanged { editable ->
            val next = editable?.toString().orEmpty()
            binding.runningSearchClear.isVisible = next.isNotEmpty()
            viewModel.setQuery(next)
        }

        binding.chipAppsOnly.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setAppsOnly(isChecked)
        }
        binding.chipUserOnly.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setUserAppsOnly(isChecked)
        }

        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            renderState(state)
        }

        viewModel.ensureLoaded(requireContext())
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_running, menu)
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_refresh) {
            if (isAdded) {
                viewModel.loadProcesses(requireContext())
            }
            return true
        }
        return false
    }

    private fun renderState(state: RunningUiState) {
        val b = _binding ?: return
        val ctx = requireContext()

        if (b.chipAppsOnly.isChecked != state.appsOnly) {
            b.chipAppsOnly.isChecked = state.appsOnly
        }
        if (b.chipUserOnly.isChecked != state.userAppsOnly) {
            b.chipUserOnly.isChecked = state.userAppsOnly
        }

        b.runningPrivilegeBadge.text = when (state.privilege) {
            RunningPrivilege.ROOT,
            RunningPrivilege.SHIZUKU_ROOT -> getString(R.string.running_priv_root)
            RunningPrivilege.SHIZUKU_ADB -> getString(R.string.running_priv_shizuku)
            RunningPrivilege.PRIVAPP -> getString(R.string.running_priv_privapp)
            RunningPrivilege.READ_ONLY -> getString(R.string.running_priv_readonly)
        }

        val mem = state.memoryInfo
        if (mem != null && mem.totalKb > 0L) {
            val totalStr = Formatter.formatShortFileSize(ctx, mem.totalKb * 1024L)
            val usedStr = Formatter.formatShortFileSize(ctx, mem.usedKb * 1024L)
            val availStr = Formatter.formatShortFileSize(ctx, mem.availableKb * 1024L)
            val pct = ((mem.usedKb * 100L) / mem.totalKb).toInt().coerceIn(0, 100)
            b.runningMemoryBar.setProgressCompat(pct, false)
            b.runningMemorySummary.text = getString(R.string.running_memory_summary, usedStr, totalStr, availStr)
        } else {
            b.runningMemoryBar.setProgressCompat(0, false)
            b.runningMemorySummary.text = getString(R.string.running_mem_unknown)
        }

        val filtered = filterGroups(state)
        val filteredProcessCount = filtered.sumOf { it.processes.size }
        b.runningCountsSummary.text = getString(
            R.string.running_counts_summary,
            filtered.size,
            filteredProcessCount
        )

        val rows = buildList {
            if (state.privilege.isReadOnly) {
                add(
                    RunningRow.Warning(
                        title = getString(R.string.running_readonly_title),
                        message = getString(R.string.running_readonly_banner),
                        badge = getString(R.string.running_priv_readonly)
                    )
                )
            }
            filtered.forEach { group ->
                add(
                    RunningRow.AppRow(
                        group = group,
                        canAction = canShowActions(group)
                    )
                )
            }
        }

        runningAdapter.submitList(rows)
        val showInitial = state.isLoading && state.allGroups.isEmpty()
        b.runningInitialLoading.isVisible = showInitial
        if (!state.isLoading && b.runningRefresh.isRefreshing) {
            b.runningRefresh.isRefreshing = false
        }
        syncPullHaloIndicator()

        b.runningEmptyText.isVisible = !showInitial && filtered.isEmpty()
        b.runningRecyclerView.isVisible = !showInitial && rows.isNotEmpty()
    }

    private fun filterGroups(state: RunningUiState): List<AppProcessItem> {
        val trimmed = state.query.trim()
        return state.allGroups.filter { group ->
            if (state.appsOnly && !group.isInstalled) return@filter false
            if (state.userAppsOnly && (!group.isInstalled || group.isSystemApp)) return@filter false
            if (trimmed.isEmpty()) return@filter true
            group.appLabel.contains(trimmed, ignoreCase = true) ||
                (group.packageName?.contains(trimmed, ignoreCase = true) == true) ||
                group.processes.any { proc ->
                    proc.name.contains(trimmed, ignoreCase = true) ||
                        proc.pid.toString().contains(trimmed)
                }
        }
    }

    private fun canShowActions(group: AppProcessItem): Boolean =
        group.isInstalled && group.packageName != null

    private fun handleAppClick(group: AppProcessItem) {
        val pkg = group.packageName
        if (group.isInstalled && pkg != null) {
            openAppDetails(pkg)
        }
    }

    private fun showActionsDialog(group: AppProcessItem) {
        if (!isAdded) return
        val pkg = group.packageName ?: return
        if (!group.isInstalled) return
        val state = viewModel.uiState.value ?: return

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += getString(R.string.running_action_inspect) to { openAppDetails(pkg) }

        if (pkg != BuildConfig.APPLICATION_ID) {
            if (state.privilege.canForceStop && !state.isMutating) {
                actions += getString(R.string.action_force_stop) to {
                    viewModel.forceStopApp(requireContext(), pkg) { success ->
                        if (isAdded && !success) {
                            HUI.showToast(R.string.running_force_stop_failed, group.appLabel)
                        }
                    }
                }
            }
            if (HailData.workingMode != HailData.MODE_DEFAULT && !state.isMutating) {
                val targetFrozen = !group.isFrozen
                val labelRes = if (targetFrozen) R.string.action_freeze else R.string.action_unfreeze
                actions += getString(labelRes) to {
                    viewModel.toggleFreezeApp(requireContext(), pkg, targetFrozen) { success ->
                        if (isAdded && !success) {
                            val errRes = if (targetFrozen) {
                                R.string.running_freeze_failed
                            } else {
                                R.string.running_unfreeze_failed
                            }
                            HUI.showToast(errRes, group.appLabel)
                        }
                    }
                }
            }
        }

        val labels = actions.map { it.first }.toTypedArray()
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(group.appLabel)
            .setItems(labels) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openAppDetails(packageName: String) {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_running) return
        lastNavTime = now
        runCatching {
            navController.navigate(
                R.id.nav_details,
                bundleOf("packageName" to packageName)
            )
        }
    }

    private fun syncPullHaloIndicator() {
        val b = _binding ?: return
        val state = viewModel.uiState.value ?: return
        val isInitial = state.isLoading && state.allGroups.isEmpty()
        if (isInitial) {
            if (b.runningRefreshHalo.isVisible) b.runningRefreshHalo.isVisible = false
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
                if (!b.runningRefreshHalo.isVisible) b.runningRefreshHalo.isVisible = true
                val targetY = circle!!.top.toFloat()
                if (b.runningRefreshHalo.translationY != targetY) {
                    b.runningRefreshHalo.translationY = targetY
                }
                val scale = circle.scaleX.coerceIn(0f, 1f)
                if (b.runningRefreshHalo.scaleX != scale) {
                    b.runningRefreshHalo.scaleX = scale
                    b.runningRefreshHalo.scaleY = scale
                }
            }

            isManualRefresh -> {
                val topOffsetPx = 16f * resources.displayMetrics.density
                if (!b.runningRefreshHalo.isVisible) b.runningRefreshHalo.isVisible = true
                if (b.runningRefreshHalo.translationY != topOffsetPx) {
                    b.runningRefreshHalo.translationY = topOffsetPx
                }
                if (b.runningRefreshHalo.scaleX != 1f) {
                    b.runningRefreshHalo.scaleX = 1f
                    b.runningRefreshHalo.scaleY = 1f
                }
            }

            else -> {
                if (b.runningRefreshHalo.isVisible) b.runningRefreshHalo.isVisible = false
            }
        }
    }

    override fun onDestroyView() {
        refreshPreDrawListener?.let { listener ->
            _binding?.runningRefresh?.viewTreeObserver?.let { observer ->
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
        }
        refreshPreDrawListener = null
        refreshCircleView = null
        _binding?.runningRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
