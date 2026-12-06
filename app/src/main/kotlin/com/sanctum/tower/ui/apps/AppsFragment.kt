package com.sanctum.tower.ui.apps

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.FragmentAppsBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.marginRelative
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.apps.batch.BatchActionType
import com.sanctum.tower.ui.apps.batch.BatchProgress
import com.sanctum.tower.ui.apps.batch.BatchResult
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HUI

class AppsFragment : MainFragment(), AppsAdapter.OnItemClickListener, AppsAdapter.OnItemCheckedChangeListener,
    MenuProvider {

    private val model: AppsViewModel by viewModels()

    private var _binding: FragmentAppsBinding? = null
    private val binding get() = _binding!!
    private lateinit var appsAdapter: AppsAdapter

    // Prevent the same data from being filtered twice in `onCreateView`
    private var lastAppsHash: Int = 0
    private var lastQuery: String = ""
    private val isAppsChanged get() = model.apps.value.hashCode() != lastAppsHash
    private val isQueryChanged get() = model.query.value != lastQuery
    private var lastNavTime = 0L

    private var batchProgressDialog: AlertDialog? = null
    private var batchProgressMessageView: TextView? = null
    private var paletteVisibleState: Boolean = false

    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (model.isBatchRunning.value == true) return
            model.clearSelection()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backPressedCallback)

        _binding = FragmentAppsBinding.inflate(inflater, container, false)
        appsAdapter = AppsAdapter().apply {
            onItemClickListener = this@AppsFragment
            onItemCheckedChangeListener = this@AppsFragment
            onInfoClickListener = { info ->
                openAppDetails(info.packageName)
            }
            onRowLongClickListener = { info ->
                model.enterSelection(info.packageName)
            }
            onSelectionToggleListener = { info ->
                model.toggleSelection(info.packageName)
            }
        }
        binding.refresh.apply {
            setColorSchemeColors(Color.TRANSPARENT)
            setProgressBackgroundColorSchemeColor(Color.TRANSPARENT)
            setOnRefreshListener { model.updateAppList(force = true, immediateIndicator = true) }
            applyDefaultInsetter { marginRelative(isRtl, start = !isLandscape, end = true) }
        }
        binding.appsRefreshHalo.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.appsInitialLoading.apply {
            applyDefaultInsetter {
                marginRelative(isRtl, start = !isLandscape, end = true)
            }
            alignCenterToHaloMotif(binding.root)
        }
        binding.recyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = GridLayoutManager(activity, resources.getInteger(R.integer.apps_span))
            adapter = appsAdapter
            applyDefaultInsetter { paddingRelative(isRtl, bottom = isLandscape) }
            applyBottomDockPadding()
        }

        setupBatchPalette()
        observeViewModel()

        return binding.root
    }

    private fun setupBatchPalette() {
        val baseMarginBottom = resources.getDimensionPixelSize(R.dimen.padding_small)
        binding.batchPalette.apply {
            applyDefaultInsetter {
                marginRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                activity.bottomDockClearance.collect { clearance ->
                    if (!isLandscape) {
                        _binding?.batchPalette?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                            bottomMargin = baseMarginBottom + clearance
                        }
                    }
                }
            }
        }
        binding.btnBatchSelectAll.setOnClickListener { model.selectAllDisplayed() }
        binding.btnBatchInvert.setOnClickListener { model.invertDisplayedSelection() }
        binding.btnBatchClear.setOnClickListener { model.clearSelection() }
        binding.btnBatchFreeze.setOnClickListener {
            val action = if (shouldBatchUnfreeze()) BatchActionType.UNFREEZE else BatchActionType.FREEZE
            model.executeBatch(action)
        }
        binding.btnBatchUninstall.setOnClickListener { confirmBatchUninstall() }
        binding.btnBatchReinstall.setOnClickListener { model.executeBatch(BatchActionType.REINSTALL) }
    }

    private fun observeViewModel() {
        model.isInitialLoading.observe(viewLifecycleOwner) {
            updateLoadingIndicators()
        }
        model.isRefreshing.observe(viewLifecycleOwner) {
            updateLoadingIndicators()
        }
        model.apps.apply {
            lastAppsHash = value.hashCode()
            observe(viewLifecycleOwner) {
                if (isAppsChanged) updateDisplayAppList()
                else model.finishRefreshing()
                lastAppsHash = it.hashCode()
            }
        }
        model.query.apply {
            lastQuery = value ?: ""
            observe(viewLifecycleOwner) {
                if (isQueryChanged) updateDisplayAppList()
                lastQuery = it
            }
        }
        model.displayApps.observe(viewLifecycleOwner) {
            appsAdapter.submitList(it)
            updateLoadingIndicators()
        }
        model.isSelectionMode.observe(viewLifecycleOwner) { inSelection ->
            backPressedCallback.isEnabled = inSelection
            updateSelectionUi()
        }
        model.selectedPackages.observe(viewLifecycleOwner) {
            updateSelectionUi()
        }
        model.isBatchRunning.observe(viewLifecycleOwner) { running ->
            updateSelectionUi()
            if (running) showBatchProgressDialog()
            else dismissBatchProgressDialog()
        }
        model.batchProgress.observe(viewLifecycleOwner) { progress ->
            if (progress != null) updateBatchProgressMessage(progress)
        }
        model.batchResult.observe(viewLifecycleOwner) { result ->
            if (result != null) {
                model.consumeBatchResult()
                handleBatchResult(result)
            }
        }
    }

    private fun updateLoadingIndicators() {
        val b = _binding ?: return
        val isInitial = model.isInitialLoading.value == true && appsAdapter.itemCount == 0
        val isManualRefresh = model.isRefreshing.value == true && model.isBatchRunning.value != true
        b.appsInitialLoading.isVisible = isInitial
        if (!isManualRefresh && b.refresh.isRefreshing) {
            b.refresh.isRefreshing = false
        }
        syncPullHaloIndicator()
    }

    private fun syncPullHaloIndicator() {
        val b = _binding ?: return
        val isInitial = model.isInitialLoading.value == true && appsAdapter.itemCount == 0
        if (isInitial) {
            if (b.appsRefreshHalo.isVisible) b.appsRefreshHalo.isVisible = false
            return
        }
        val isManualRefresh = model.isRefreshing.value == true && model.isBatchRunning.value != true
        if (isManualRefresh) {
            val topOffsetPx = 16f * resources.displayMetrics.density
            if (!b.appsRefreshHalo.isVisible) b.appsRefreshHalo.isVisible = true
            if (b.appsRefreshHalo.translationY != topOffsetPx) {
                b.appsRefreshHalo.translationY = topOffsetPx
            }
            if (b.appsRefreshHalo.scaleX != 1f) {
                b.appsRefreshHalo.scaleX = 1f
                b.appsRefreshHalo.scaleY = 1f
            }
        } else {
            if (b.appsRefreshHalo.isVisible) b.appsRefreshHalo.isVisible = false
        }
    }

    private fun shouldBatchUnfreeze(): Boolean {
        val targets = model.getSelectedTargets()
        return targets.isNotEmpty() && targets.all { AppManager.isAppFrozen(it) }
    }

    private fun updateSelectionUi() {
        val b = _binding ?: return
        val inSelection = model.isSelectionMode.value == true
        val selected = model.selectedPackages.value.orEmpty()
        val isRunning = model.isBatchRunning.value == true

        appsAdapter.updateSelection(inSelection, selected)

        b.batchCountText.text = getString(R.string.batch_selected_count, selected.size)
        val targets = if (selected.isEmpty()) emptyList() else model.getSelectedTargets()
        val hasSelection = targets.isNotEmpty() && !isRunning
        val allFrozen = targets.isNotEmpty() && targets.all { AppManager.isAppFrozen(it) }
        val hasUninstalled = targets.any { HPackages.isAppUninstalled(it) }

        b.btnBatchSelectAll.isEnabled = !isRunning
        b.btnBatchInvert.isEnabled = !isRunning
        b.btnBatchClear.isEnabled = !isRunning

        val toggleColor = ContextCompat.getColor(
            requireContext(),
            if (allFrozen) R.color.md_theme_secondary else R.color.color_sanctum_halo
        )
        b.btnBatchFreeze.apply {
            isEnabled = hasSelection
            setText(if (allFrozen) R.string.action_unfreeze else R.string.action_freeze)
            setIconResource(if (allFrozen) R.drawable.ic_round_unfrozen else R.drawable.ic_round_frozen)
            setTextColor(toggleColor)
            iconTint = ColorStateList.valueOf(toggleColor)
        }

        b.btnBatchUninstall.isEnabled = hasSelection
        b.btnBatchReinstall.isVisible = hasUninstalled
        b.btnBatchReinstall.isEnabled = hasSelection && hasUninstalled
        b.btnBatchReinstall.alpha = if (hasSelection && hasUninstalled) 1f else 0.45f

        b.refresh.isEnabled = !inSelection && !isRunning
        animatePalette(inSelection)
    }

    private fun animatePalette(show: Boolean) {
        val palette = _binding?.batchPalette ?: return
        if (show == paletteVisibleState && (show == palette.isVisible)) return
        paletteVisibleState = show

        palette.animate().cancel()
        if (show) {
            palette.isVisible = true
            palette.post {
                val p = _binding?.batchPalette ?: return@post
                val targetShift = (p.height.takeIf { it > 0 } ?: 160).toFloat()
                if (p.translationY == 0f && p.alpha == 1f) {
                    p.translationY = targetShift
                    p.alpha = 0f
                }
                p.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(180L)
                    .start()
                val rv = _binding?.recyclerView ?: return@post
                val dockExtra = if (!isLandscape) activity.bottomDockClearance.value else 0
                val extraBottom = p.height + resources.getDimensionPixelSize(R.dimen.padding_medium) + dockExtra
                if (rv.paddingBottom < extraBottom) {
                    rv.setPaddingRelative(rv.paddingStart, rv.paddingTop, rv.paddingEnd, extraBottom)
                }
            }
        } else {
            val shift = (palette.height.takeIf { it > 0 } ?: 160).toFloat()
            palette.animate()
                .translationY(shift)
                .alpha(0f)
                .setDuration(150L)
                .withEndAction {
                    _binding?.batchPalette?.let { p ->
                        p.isVisible = false
                        p.translationY = 0f
                        p.alpha = 1f
                    }
                    _binding?.recyclerView?.let { rv ->
                        val dockExtra = if (!isLandscape) activity.bottomDockClearance.value else 0
                        rv.setPaddingRelative(rv.paddingStart, rv.paddingTop, rv.paddingEnd, dockExtra)
                        rv.applyDefaultInsetter { paddingRelative(isRtl, bottom = isLandscape) }
                    }
                }
                .start()
        }
    }

    private fun confirmBatchUninstall() {
        val targets = model.getSelectedTargets()
        if (targets.isEmpty() || !isAdded) return
        val pm = requireContext().packageManager
        val labels = targets.map { info -> AppIconCache.getLabel(info, pm) }
        val preview = buildUninstallPreviewList(labels)
        MaterialAlertDialogBuilder(activity)
            .setTitle(getString(R.string.confirm_batch_uninstall_title, targets.size))
            .setMessage(getString(R.string.confirm_batch_uninstall_body, targets.size, preview))
            .setPositiveButton(R.string.action_uninstall) { _, _ ->
                model.executeBatch(BatchActionType.UNINSTALL)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildUninstallPreviewList(labels: List<CharSequence>): String {
        val maxVisible = 5
        val shown = labels.take(maxVisible).joinToString(separator = "\n") { "• $it" }
        val remaining = labels.size - maxVisible
        return if (remaining > 0) {
            "$shown\n${getString(R.string.confirm_batch_uninstall_more, remaining)}"
        } else {
            shown
        }
    }

    private fun showBatchProgressDialog() {
        if (!isAdded) return
        val host = activity
        if (host.isFinishing || host.isDestroyed) return
        if (batchProgressDialog?.isShowing == true) return

        val dialogView = layoutInflater.inflate(R.layout.dialog_progress, null)
        batchProgressMessageView = dialogView.findViewById(R.id.progress_message)
        model.batchProgress.value?.let(::updateBatchProgressMessage)
        batchProgressDialog = MaterialAlertDialogBuilder(host)
            .setView(dialogView)
            .setCancelable(false)
            .show()
            .also { dialog ->
                dialog.window?.let { window ->
                    val offsetPx = -(46f * resources.displayMetrics.density).toInt()
                    window.attributes = window.attributes.apply { y = offsetPx }
                }
            }
    }

    private fun updateBatchProgressMessage(progress: BatchProgress) {
        val textRes = when (progress.action) {
            BatchActionType.FREEZE -> R.string.batch_progress_freeze
            BatchActionType.UNFREEZE -> R.string.batch_progress_unfreeze
            BatchActionType.UNINSTALL -> R.string.batch_progress_uninstall
            BatchActionType.REINSTALL -> R.string.batch_progress_reinstall
        }
        batchProgressMessageView?.text = getString(
            textRes,
            progress.current,
            progress.total,
            progress.currentLabel
        )
    }

    private fun dismissBatchProgressDialog() {
        val dialog = batchProgressDialog
        batchProgressDialog = null
        batchProgressMessageView = null
        if (dialog != null && dialog.isShowing) {
            val host = activity
            if (!host.isFinishing && !host.isDestroyed) {
                runCatching { dialog.dismiss() }
            }
        }
    }

    private fun handleBatchResult(result: BatchResult) {
        if (!isAdded) return
        when {
            result.requiresWorkingMode -> {
                MaterialAlertDialogBuilder(activity)
                    .setMessage(R.string.msg_guide)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }

            result.shizukuRootRequired -> {
                MaterialAlertDialogBuilder(activity)
                    .setMessage(R.string.shizuku_hide_adb)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }

            result.shizukuUnavailableReason != null -> {
                HUI.showToast(result.shizukuUnavailableReason, isLengthLong = true)
            }

            result.total == 0 -> {
                HUI.showToast(R.string.batch_result_noop)
            }

            else -> {
                if (result.failed > 0) {
                    val msg = when (result.action) {
                        BatchActionType.FREEZE ->
                            getString(R.string.batch_result_freeze_partial, result.succeeded, result.failed)

                        BatchActionType.UNFREEZE ->
                            getString(R.string.batch_result_unfreeze_partial, result.succeeded, result.failed)

                        BatchActionType.UNINSTALL ->
                            getString(R.string.batch_result_uninstall_partial, result.succeeded, result.failed)

                        BatchActionType.REINSTALL ->
                            getString(R.string.batch_result_reinstall_partial, result.succeeded, result.failed)
                    }
                    HUI.showToast(msg, isLengthLong = true)
                } else if (result.action == BatchActionType.REINSTALL) {
                    HUI.showToast(getString(R.string.batch_result_reinstall_success, result.succeeded))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.refreshIfStale()
    }

    private fun openAppDetails(packageName: String) {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_apps) return
        lastNavTime = now
        runCatching {
            navController.navigate(
                R.id.nav_details,
                bundleOf("packageName" to packageName)
            )
        }
    }

    private fun openRunningApps() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_apps) return
        lastNavTime = now
        runCatching {
            navController.navigate(R.id.nav_running)
        }
    }

    private fun openUsageStats() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_apps) return
        lastNavTime = now
        runCatching {
            navController.navigate(R.id.nav_usage)
        }
    }

    private fun openDebloat() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_apps) return
        lastNavTime = now
        runCatching {
            navController.navigate(R.id.nav_debloat)
        }
    }

    private fun openOneClick() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_apps) return
        lastNavTime = now
        runCatching {
            navController.navigate(R.id.nav_one_click)
        }
    }

    override fun onItemClick(buttonView: CompoundButton) {
//        buttonView.toggle()
    }

    override fun onItemCheckedChange(
        buttonView: CompoundButton, isChecked: Boolean, packageName: String
    ) {
        if (isChecked) HailData.addCheckedApp(packageName)
        else HailData.removeCheckedApp(packageName)
        buttonView.isChecked = HailData.isChecked(packageName)
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_apps, menu)
        val searchView = menu.findItem(R.id.action_search)?.actionView as? SearchView ?: return
        if (HailData.nineKeySearch) {
            val editText = searchView.findViewById<EditText>(androidx.appcompat.R.id.search_src_text)
            editText?.inputType = InputType.TYPE_CLASS_PHONE
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                model.postQuery(newText, if (newText.isEmpty()) 0L else 300L)
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                model.postQuery(query, 0L)
                return true
            }
        })
    }

    override fun onPrepareMenu(menu: Menu) {
        super.onPrepareMenu(menu)
        menu.findItem(
            when (HailData.sortBy) {
                HailData.SORT_INSTALL -> R.id.sort_by_install
                HailData.SORT_UPDATE -> R.id.sort_by_update
                else -> R.id.sort_by_name
            }
        )?.isChecked = true
        menu.findItem(
            if (HailData.filterSystemApps) R.id.filter_system_apps else R.id.filter_user_apps
        )?.isChecked = true
        menu.findItem(R.id.filter_frozen_apps)?.isChecked = HailData.filterFrozenApps
        menu.findItem(R.id.filter_unfrozen_apps)?.isChecked = HailData.filterUnfrozenApps
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_running_apps -> {
                openRunningApps()
                return true
            }
            R.id.action_usage_stats -> {
                openUsageStats()
                return true
            }
            R.id.action_debloat -> {
                openDebloat()
                return true
            }
            R.id.action_one_click -> {
                openOneClick()
                return true
            }
            R.id.sort_by_name -> changeAppsSort(HailData.SORT_NAME, item)
            R.id.sort_by_install -> changeAppsSort(HailData.SORT_INSTALL, item)
            R.id.sort_by_update -> changeAppsSort(HailData.SORT_UPDATE, item)
            R.id.filter_user_apps -> changeAppsFilter(HailData.FILTER_USER_APPS, item)
            R.id.filter_system_apps -> MaterialAlertDialogBuilder(activity).setMessage(R.string.freeze_system_app)
                .setPositiveButton(R.string.action_continue) { _, _ ->
                    changeAppsFilter(HailData.FILTER_SYSTEM_APPS, item)
                }.setNegativeButton(android.R.string.cancel, null).show()

            R.id.filter_frozen_apps -> changeAppsFilter(HailData.FILTER_FROZEN_APPS, item)
            R.id.filter_unfrozen_apps -> changeAppsFilter(HailData.FILTER_UNFROZEN_APPS, item)
        }
        return false
    }

    private fun changeAppsSort(sort: String, item: MenuItem) {
        item.isChecked = true
        HailData.changeAppsSort(sort)
        updateDisplayAppList()
    }

    private fun changeAppsFilter(filter: String, item: MenuItem) {
        when (item.itemId) {
            R.id.filter_user_apps -> {
                item.isChecked = true
                HailData.changeAppsFilter(filter, item.isChecked)
                HailData.changeAppsFilter(HailData.FILTER_SYSTEM_APPS, false)
            }

            R.id.filter_system_apps -> {
                item.isChecked = true
                HailData.changeAppsFilter(filter, item.isChecked)
                HailData.changeAppsFilter(HailData.FILTER_USER_APPS, false)
            }

            else -> {
                item.isChecked = !item.isChecked
                HailData.changeAppsFilter(filter, item.isChecked)
            }
        }
        updateDisplayAppList()
    }

    private fun updateDisplayAppList() = model.updateDisplayAppList()

    override fun onDestroyView() {
        dismissBatchProgressDialog()
        _binding?.batchPalette?.animate()?.cancel()
        _binding?.recyclerView?.adapter = null
        appsAdapter.onDestroy()
        paletteVisibleState = false
        super.onDestroyView()
        _binding = null
    }
}