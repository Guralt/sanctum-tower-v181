package com.sanctum.tower.ui.debloat

import android.content.DialogInterface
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.DialogDebloatDangerousBinding
import com.sanctum.tower.databinding.FragmentDebloatBinding
import com.sanctum.tower.debloat.DebloatCatalogLoader
import com.sanctum.tower.debloat.DebloatObject
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.marginRelative
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI

class DebloatFragment : MainFragment(), MenuProvider {

    private val viewModel: DebloatViewModel by viewModels()

    private var _binding: FragmentDebloatBinding? = null
    private val binding get() = _binding!!

    private lateinit var debloatAdapter: DebloatAdapter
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
        _binding = FragmentDebloatBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.debloatRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.debloatRecyclerView.applyBottomDockPadding()
        binding.debloatRefreshHalo.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.debloatInitialLoading.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }

        if (HTarget.S) {
            binding.debloatHeaderCard.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.debloatSearchBar.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.debloatFilterScroll.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.debloatRefreshHalo.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.debloatInitialLoading.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.debloatEmptyText.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            binding.debloatRecyclerView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        }

        debloatAdapter = DebloatAdapter(
            onAppClick = { entry -> openAppDetails(entry.packageName) },
            onFreezeClick = ::handleFreezeEntryClick
        )

        binding.debloatRecyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = LinearLayoutManager(requireContext())
            adapter = debloatAdapter
        }

        binding.debloatRefresh.apply {
            setColorSchemeColors(Color.TRANSPARENT)
            setProgressBackgroundColorSchemeColor(Color.TRANSPARENT)
            refreshCircleView = (0 until childCount)
                .map { getChildAt(it) }
                .firstOrNull { it !== binding.debloatRecyclerView }
                ?.apply {
                    alpha = 0f
                    elevation = 0f
                    outlineProvider = null
                }
            setOnRefreshListener {
                viewModel.loadCatalog(requireContext())
            }
        }
        refreshPreDrawListener = ViewTreeObserver.OnPreDrawListener {
            syncPullHaloIndicator()
            true
        }.also { listener ->
            binding.debloatRefresh.viewTreeObserver.addOnPreDrawListener(listener)
        }

        binding.debloatSearchClear.setOnClickListener {
            binding.debloatSearchInput.setText("")
        }
        binding.debloatSearchInput.doAfterTextChanged { editable ->
            val next = editable?.toString().orEmpty()
            binding.debloatSearchClear.isVisible = next.isNotEmpty()
            viewModel.setQuery(next)
        }

        binding.debloatFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextFilter = when (checkedId) {
                R.id.chip_debloat_safe -> DebloatFilter.SAFE
                R.id.chip_debloat_caution -> DebloatFilter.CAUTION
                R.id.chip_debloat_dangerous -> DebloatFilter.DANGEROUS
                else -> DebloatFilter.ALL
            }
            viewModel.setFilter(nextFilter)
        }

        binding.btnDebloatManufacturer.setOnClickListener {
            showManufacturerDialog()
        }

        binding.btnFreezeAllSafe.setOnClickListener {
            confirmFreezeAllSafe()
        }

        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            renderState(state)
        }

        viewModel.ensureLoaded(requireContext())
    }

    override fun onResume() {
        super.onResume()
        if (isAdded) {
            viewModel.refreshFreezeStatesOnly(requireContext())
        }
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_debloat, menu)
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_refresh) {
            if (isAdded) {
                viewModel.loadCatalog(requireContext())
            }
            return true
        }
        return false
    }

    private fun renderState(state: DebloatUiState) {
        val b = _binding ?: return

        val profile = state.selectedProfile
        b.btnDebloatManufacturer.text = profile?.displayName ?: getString(R.string.debloat_manufacturer_all)

        val expectedChipId = when (state.filter) {
            DebloatFilter.ALL -> R.id.chip_debloat_all
            DebloatFilter.SAFE -> R.id.chip_debloat_safe
            DebloatFilter.CAUTION -> R.id.chip_debloat_caution
            DebloatFilter.DANGEROUS -> R.id.chip_debloat_dangerous
        }
        if (b.debloatFilterChips.checkedChipId != expectedChipId) {
            b.debloatFilterChips.check(expectedChipId)
        }

        val profileMatched = state.installedMatches.filter { entry ->
            DebloatCatalogLoader.matchesManufacturerProfile(entry, profile)
        }

        val trimmed = state.query.trim()
        val searched = if (trimmed.isEmpty()) {
            profileMatched
        } else {
            profileMatched.filter { entry ->
                entry.displayLabel.contains(trimmed, ignoreCase = true) ||
                    entry.packageName.contains(trimmed, ignoreCase = true) ||
                    entry.type.contains(trimmed, ignoreCase = true) ||
                    (entry.description?.contains(trimmed, ignoreCase = true) == true) ||
                    (entry.warning?.contains(trimmed, ignoreCase = true) == true)
            }
        }

        val filtered = when (state.filter) {
            DebloatFilter.ALL -> searched
            DebloatFilter.SAFE -> searched.filter { it.isSafeTier }
            DebloatFilter.CAUTION -> searched.filter { it.isCautionTier }
            DebloatFilter.DANGEROUS -> searched.filter { it.isUnsafeTier }
        }

        val safeCount = profileMatched.count { it.isSafeTier }
        val frozenCount = profileMatched.count { it.isFrozen }
        b.debloatHeaderSummary.text = getString(
            R.string.debloat_header_summary,
            profileMatched.size,
            safeCount,
            frozenCount
        )

        val pendingSafe = searched.filter { it.isSafeTier && !it.isFrozen }
        val hasWorkingMode = state.workingMode != HailData.MODE_DEFAULT
        val canAction = !state.isMutating && !state.isLoading

        b.btnFreezeAllSafe.apply {
            text = if (pendingSafe.isNotEmpty()) {
                getString(R.string.debloat_freeze_all_safe_count, pendingSafe.size)
            } else {
                getString(R.string.debloat_freeze_all_safe)
            }
            val enabled = canAction && pendingSafe.isNotEmpty()
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
        }

        val rows = buildList {
            if (!hasWorkingMode) {
                add(
                    DebloatRow.Warning(
                        title = getString(R.string.mode_default),
                        message = getString(R.string.debloat_freeze_blocked_mode)
                    )
                )
            }
            filtered.forEach { entry ->
                add(
                    DebloatRow.EntryRow(
                        entry = entry,
                        canFreezeAction = canAction
                    )
                )
            }
        }

        debloatAdapter.submitList(rows)
        val showInitial = state.isLoading && !state.hasLoadedOnce
        b.debloatInitialLoading.isVisible = showInitial
        if (!state.isLoading && b.debloatRefresh.isRefreshing) {
            b.debloatRefresh.isRefreshing = false
        }
        syncPullHaloIndicator()

        b.debloatEmptyText.isVisible = !showInitial && filtered.isEmpty()
        b.debloatRecyclerView.isVisible = !showInitial && rows.isNotEmpty()
    }

    private fun showManufacturerDialog() {
        if (!isAdded) return
        val state = viewModel.uiState.value ?: return
        val profiles = state.profiles.ifEmpty {
            DebloatCatalogLoader.getAvailableProfiles(getString(R.string.debloat_manufacturer_all))
        }
        val names = profiles.map { it.displayName }.toTypedArray()
        val checkedIdx = profiles.indexOfFirst { it.id == state.selectedProfileId }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.debloat_manufacturer_dialog_title)
            .setSingleChoiceItems(names, checkedIdx) { dialog, which ->
                dialog.dismiss()
                viewModel.setProfile(profiles[which].id)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmFreezeAllSafe() {
        if (!isAdded) return
        val state = viewModel.uiState.value ?: return
        if (state.workingMode == HailData.MODE_DEFAULT) {
            showSelectWorkingModeDialog()
            return
        }
        val profile = state.selectedProfile
        val trimmed = state.query.trim()
        val safePending = state.installedMatches
            .filter { DebloatCatalogLoader.matchesManufacturerProfile(it, profile) }
            .filter { entry ->
                trimmed.isEmpty() ||
                    entry.displayLabel.contains(trimmed, ignoreCase = true) ||
                    entry.packageName.contains(trimmed, ignoreCase = true) ||
                    entry.type.contains(trimmed, ignoreCase = true) ||
                    (entry.description?.contains(trimmed, ignoreCase = true) == true) ||
                    (entry.warning?.contains(trimmed, ignoreCase = true) == true)
            }
            .filter { it.isSafeTier && !it.isFrozen }

        if (safePending.isEmpty()) {
            HUI.showToast(R.string.debloat_no_safe_pending)
            return
        }

        val maxPreview = 6
        val shown = safePending.take(maxPreview).joinToString("\n") { "• ${it.displayLabel}" }
        val remaining = safePending.size - maxPreview
        val previewText = if (remaining > 0) {
            "$shown\n${getString(R.string.confirm_batch_uninstall_more, remaining)}"
        } else {
            shown
        }

        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(getString(R.string.debloat_confirm_batch_safe_title, safePending.size))
            .setMessage(getString(R.string.debloat_confirm_batch_safe_message, safePending.size, previewText))
            .setPositiveButton(R.string.action_freeze) { _, _ ->
                executeFreezeBatch(safePending, singleLabel = null)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun handleFreezeEntryClick(entry: DebloatObject) {
        if (!isAdded || entry.isFrozen) return
        val workingMode = viewModel.uiState.value?.workingMode ?: HailData.workingMode
        if (workingMode == HailData.MODE_DEFAULT) {
            showSelectWorkingModeDialog()
            return
        }

        when {
            entry.isUnsafeTier -> showDangerousConfirmDialog(entry)
            entry.isCautionTier -> showCautionConfirmDialog(entry)
            else -> executeFreezeBatch(listOf(entry), singleLabel = entry.displayLabel)
        }
    }

    private fun showSelectWorkingModeDialog() {
        if (!isAdded) return
        MaterialAlertDialogBuilder(requireActivity())
            .setMessage(R.string.msg_guide)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showCautionConfirmDialog(entry: DebloatObject) {
        if (!isAdded) return
        val detailNote = entry.warning?.takeIf { it.isNotBlank() }
            ?: entry.description?.takeIf { it.isNotBlank() }
            ?: getString(R.string.debloat_default_caution_note)

        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.debloat_confirm_caution_title)
            .setMessage(
                getString(
                    R.string.debloat_confirm_caution_message,
                    entry.displayLabel,
                    entry.packageName,
                    detailNote
                )
            )
            .setPositiveButton(R.string.action_freeze) { _, _ ->
                executeFreezeBatch(listOf(entry), singleLabel = entry.displayLabel)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDangerousConfirmDialog(entry: DebloatObject) {
        if (!isAdded) return
        val detailNote = entry.warning?.takeIf { it.isNotBlank() }
            ?: entry.description?.takeIf { it.isNotBlank() }
            ?: getString(R.string.debloat_default_caution_note)

        val dialogBinding = DialogDebloatDangerousBinding.inflate(layoutInflater)
        dialogBinding.debloatDangerousMessage.text = getString(
            R.string.debloat_confirm_dangerous_message,
            entry.displayLabel,
            entry.packageName,
            detailNote
        )

        val dialog = MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.debloat_confirm_dangerous_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_freeze) { _, _ ->
                executeFreezeBatch(listOf(entry), singleLabel = entry.displayLabel)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val positive = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            positive.isEnabled = dialogBinding.debloatDangerousCheckbox.isChecked
            dialogBinding.debloatDangerousCheckbox.setOnCheckedChangeListener { _, checked ->
                positive.isEnabled = checked
            }
        }
        dialog.show()
    }

    private fun executeFreezeBatch(entries: List<DebloatObject>, singleLabel: String?) {
        if (!isAdded || entries.isEmpty()) return
        viewModel.freezePackages(requireContext(), entries) { succeeded, failed ->
            if (!isAdded || failed <= 0) return@freezePackages
            if (entries.size == 1 && singleLabel != null) {
                HUI.showToast(R.string.debloat_freeze_failed, singleLabel)
            } else {
                HUI.showToast(
                    getString(R.string.debloat_batch_partial_failed, succeeded, failed),
                    isLengthLong = true
                )
            }
        }
    }

    private fun openAppDetails(packageName: String) {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_debloat) return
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
            if (b.debloatRefreshHalo.isVisible) b.debloatRefreshHalo.isVisible = false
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
                if (!b.debloatRefreshHalo.isVisible) b.debloatRefreshHalo.isVisible = true
                val targetY = circle!!.top.toFloat()
                if (b.debloatRefreshHalo.translationY != targetY) {
                    b.debloatRefreshHalo.translationY = targetY
                }
                val scale = circle.scaleX.coerceIn(0f, 1f)
                if (b.debloatRefreshHalo.scaleX != scale) {
                    b.debloatRefreshHalo.scaleX = scale
                    b.debloatRefreshHalo.scaleY = scale
                }
            }

            isManualRefresh -> {
                val topOffsetPx = 16f * resources.displayMetrics.density
                if (!b.debloatRefreshHalo.isVisible) b.debloatRefreshHalo.isVisible = true
                if (b.debloatRefreshHalo.translationY != topOffsetPx) {
                    b.debloatRefreshHalo.translationY = topOffsetPx
                }
                if (b.debloatRefreshHalo.scaleX != 1f) {
                    b.debloatRefreshHalo.scaleX = 1f
                    b.debloatRefreshHalo.scaleY = 1f
                }
            }

            else -> {
                if (b.debloatRefreshHalo.isVisible) b.debloatRefreshHalo.isVisible = false
            }
        }
    }

    override fun onDestroyView() {
        refreshPreDrawListener?.let { listener ->
            _binding?.debloatRefresh?.viewTreeObserver?.let { observer ->
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
        }
        refreshPreDrawListener = null
        refreshCircleView = null
        _binding?.debloatRecyclerView?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
