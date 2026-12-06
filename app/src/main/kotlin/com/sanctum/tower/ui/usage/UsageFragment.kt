package com.sanctum.tower.ui.usage

import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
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
import com.sanctum.tower.R
import com.sanctum.tower.databinding.FragmentUsageBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.marginRelative
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.usage.TimeInterval
import com.sanctum.tower.utils.HTarget

class UsageFragment : MainFragment(), MenuProvider {

    private val viewModel: UsageViewModel by viewModels()

    private var _binding: FragmentUsageBinding? = null
    private val binding get() = _binding!!

    private lateinit var usageAdapter: UsageAdapter
    private var refreshCircleView: View? = null
    private var refreshPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var lastNavTime = 0L
    private var permissionDialogShown = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        _binding = FragmentUsageBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.usageRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.usageRecyclerView.applyBottomDockPadding()
        binding.usageRefreshHalo.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.usageInitialLoading.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }

        if (HTarget.S) {
            binding.usageHeaderCard.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageSearchBar.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageIntervalChips.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageGlobalBanner.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageRefreshHalo.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageInitialLoading.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageEmptyText.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.usageRecyclerView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        }

        usageAdapter = UsageAdapter { info ->
            openAppDetails(info.packageName)
        }

        binding.usageRecyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = LinearLayoutManager(requireContext())
            adapter = usageAdapter
        }

        binding.usageRefresh.apply {
            setColorSchemeColors(Color.TRANSPARENT)
            setProgressBackgroundColorSchemeColor(Color.TRANSPARENT)
            refreshCircleView = (0 until childCount)
                .map { getChildAt(it) }
                .firstOrNull { it !== binding.usageRecyclerView }
                ?.apply {
                    alpha = 0f
                    elevation = 0f
                    outlineProvider = null
                }
            setOnRefreshListener {
                viewModel.loadUsage(requireContext())
            }
        }
        refreshPreDrawListener = ViewTreeObserver.OnPreDrawListener {
            syncPullHaloIndicator()
            true
        }.also { listener ->
            binding.usageRefresh.viewTreeObserver.addOnPreDrawListener(listener)
        }

        binding.usageSearchClear.setOnClickListener {
            binding.usageSearchInput.setText("")
        }
        binding.usageSearchInput.doAfterTextChanged { editable ->
            val next = editable?.toString().orEmpty()
            binding.usageSearchClear.isVisible = next.isNotEmpty()
            viewModel.setQuery(next)
        }

        binding.usageIntervalChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val interval = when (checkedId) {
                R.id.chip_usage_weekly -> TimeInterval.IntervalType.WEEKLY
                R.id.chip_usage_total -> TimeInterval.IntervalType.TOTAL
                else -> TimeInterval.IntervalType.DAILY
            }
            if (isAdded) {
                viewModel.setInterval(requireContext(), interval)
            }
        }

        binding.btnUsageGrantBanner.setOnClickListener {
            if (isAdded) {
                UsageFormatters.showUsageAccessDialog(requireActivity())
            }
        }

        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            renderState(state)
        }

        viewModel.ensureLoaded(requireContext())
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshIfPermissionChanged(requireContext())
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_usage, menu)
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_refresh) {
            if (isAdded) {
                viewModel.loadUsage(requireContext())
            }
            return true
        }
        return false
    }

    private fun renderState(state: UsageUiState) {
        val b = _binding ?: return

        val expectedChipId = when (state.intervalType) {
            TimeInterval.IntervalType.DAILY -> R.id.chip_usage_daily
            TimeInterval.IntervalType.WEEKLY -> R.id.chip_usage_weekly
            TimeInterval.IntervalType.TOTAL -> R.id.chip_usage_total
        }
        if (b.usageIntervalChips.checkedChipId != expectedChipId) {
            b.usageIntervalChips.check(expectedChipId)
        }

        b.usageIntervalBadge.text = when (state.intervalType) {
            TimeInterval.IntervalType.DAILY -> getString(R.string.usage_interval_daily)
            TimeInterval.IntervalType.WEEKLY -> getString(R.string.usage_interval_weekly)
            TimeInterval.IntervalType.TOTAL -> getString(R.string.usage_interval_total)
        }

        b.usageGlobalBanner.isVisible = state.hasLoadedOnce && !state.hasUsageAccess
        if (state.hasLoadedOnce && !state.hasUsageAccess && !permissionDialogShown && isAdded) {
            permissionDialogShown = true
            UsageFormatters.showUsageAccessDialog(requireActivity())
        }

        val trimmed = state.query.trim()
        val filtered = if (trimmed.isEmpty()) {
            state.items
        } else {
            state.items.filter { item ->
                item.info.appLabel.contains(trimmed, ignoreCase = true) ||
                    item.info.packageName.contains(trimmed, ignoreCase = true)
            }
        }

        val displayedCount = filtered.count { it.info.foregroundTimeMs > 0L || it.info.launchCount > 0 || trimmed.isNotEmpty() }
        val totalFgStr = UsageFormatters.formatDuration(state.totalForegroundMs)
        b.usageHeaderSummary.text = getString(
            R.string.usage_header_summary,
            totalFgStr,
            displayedCount
        )

        val maxFgMs = filtered.maxOfOrNull { it.info.foregroundTimeMs } ?: 0L
        val rows = filtered.map { item ->
            UsageRow(
                info = item.info,
                isFrozen = item.isFrozen,
                maxForegroundMs = maxFgMs
            )
        }
        usageAdapter.submitList(rows)

        val showInitial = state.isLoading && !state.hasLoadedOnce
        b.usageInitialLoading.isVisible = showInitial
        if (!state.isLoading && b.usageRefresh.isRefreshing) {
            b.usageRefresh.isRefreshing = false
        }
        syncPullHaloIndicator()

        b.usageEmptyText.isVisible = !showInitial && state.hasUsageAccess && rows.isEmpty()
        b.usageRecyclerView.isVisible = !showInitial && rows.isNotEmpty()
    }

    private fun openAppDetails(packageName: String) {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_usage) return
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
        val isInitial = state.isLoading && !state.hasLoadedOnce
        if (isInitial) {
            if (b.usageRefreshHalo.isVisible) b.usageRefreshHalo.isVisible = false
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
                if (!b.usageRefreshHalo.isVisible) b.usageRefreshHalo.isVisible = true
                val targetY = circle!!.top.toFloat()
                if (b.usageRefreshHalo.translationY != targetY) {
                    b.usageRefreshHalo.translationY = targetY
                }
                val scale = circle.scaleX.coerceIn(0f, 1f)
                if (b.usageRefreshHalo.scaleX != scale) {
                    b.usageRefreshHalo.scaleX = scale
                    b.usageRefreshHalo.scaleY = scale
                }
            }

            isManualRefresh -> {
                val topOffsetPx = 16f * resources.displayMetrics.density
                if (!b.usageRefreshHalo.isVisible) b.usageRefreshHalo.isVisible = true
                if (b.usageRefreshHalo.translationY != topOffsetPx) {
                    b.usageRefreshHalo.translationY = topOffsetPx
                }
                if (b.usageRefreshHalo.scaleX != 1f) {
                    b.usageRefreshHalo.scaleX = 1f
                    b.usageRefreshHalo.scaleY = 1f
                }
            }

            else -> {
                if (b.usageRefreshHalo.isVisible) b.usageRefreshHalo.isVisible = false
            }
        }
    }

    override fun onDestroyView() {
        refreshPreDrawListener?.let { listener ->
            _binding?.usageRefresh?.viewTreeObserver?.let { observer ->
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
        }
        refreshPreDrawListener = null
        refreshCircleView = null
        _binding?.usageRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
