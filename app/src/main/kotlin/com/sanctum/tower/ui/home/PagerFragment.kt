package com.sanctum.tower.ui.home

import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.*
import android.widget.EditText
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.R
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailApi
import com.sanctum.tower.app.HailApi.addTag
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.DialogInputBinding
import com.sanctum.tower.databinding.FragmentPagerBinding
import com.sanctum.tower.extensions.*
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.utils.*
import com.sanctum.tower.work.HWork
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

class PagerFragment : MainFragment(), PagerAdapter.OnItemClickListener, PagerAdapter.OnItemLongClickListener,
    MenuProvider {
    private val model: AppsViewModel by activityViewModels()
    private var query: String = String()
    private var lastNavTime = 0L
    private var _binding: FragmentPagerBinding? = null
    private lateinit var pagerAdapter: PagerAdapter
    private var pendingManualRefresh: Boolean = false
    private var lastAppsVersion: Long = -1L
    private var multiselect: Boolean
        set(value) {
            (parentFragment as? HomeFragment)?.multiselect = value
        }
        get() = (parentFragment as? HomeFragment)?.multiselect ?: false
    private val selectedList: MutableList<AppInfo>
        get() = (parentFragment as? HomeFragment)?.selectedList ?: mutableListOf()
    private val tabs: TabLayout? get() = (parentFragment as? HomeFragment)?.bindingOrNull?.tabs
    private val adapter: HomeAdapter? get() = (parentFragment as? HomeFragment)?.bindingOrNull?.pager?.adapter as? HomeAdapter
    private val tag: Pair<String, Int>? get() = tabs?.let { HailData.tags.getOrNull(it.selectedTabPosition) }
    private fun mainActivityOrNull(): MainActivity? = super.getActivity() as? MainActivity
    private val showFabRunnable = Runnable {
        val act = mainActivityOrNull() ?: return@Runnable
        if (isAdded && isResumed && _binding != null &&
            (act.fab.tag as? Boolean) == true &&
            act.isCurrentDestination(R.id.nav_home)
        ) {
            act.fab.show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        val b = FragmentPagerBinding.inflate(inflater, container, false)
        _binding = b
        pagerAdapter = PagerAdapter(selectedList).apply {
            onItemClickListener = this@PagerFragment
            onItemLongClickListener = this@PagerFragment
        }
        b.recyclerView.run {
            layoutManager = GridLayoutManager(
                activity, resources.getInteger(
                    if (HailData.compactIcon) R.integer.home_span_compact else R.integer.home_span
                )
            )
            adapter = pagerAdapter
            setHasFixedSize(true)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    super.onScrollStateChanged(recyclerView, newState)
                    if (!isAdded || _binding == null) return
                    val act = mainActivityOrNull() ?: return
                    when (newState) {
                        RecyclerView.SCROLL_STATE_IDLE -> act.fab.run {
                            removeCallbacks(showFabRunnable)
                            if ((tag as? Boolean) == true && act.isCurrentDestination(R.id.nav_home)) {
                                postDelayed(showFabRunnable, 1000)
                            }
                        }

                        RecyclerView.SCROLL_STATE_DRAGGING -> {
                            act.fab.removeCallbacks(showFabRunnable)
                            if ((act.fab.tag as? Boolean) == true) {
                                act.fab.hide()
                            }
                        }
                    }
                }
            })
            applyDefaultInsetter { paddingRelative(isRtl, bottom = isLandscape) }
            applyBottomDockPadding()

        }

        b.refresh.apply {
            setColorSchemeColors(Color.TRANSPARENT)
            setProgressBackgroundColorSchemeColor(Color.TRANSPARENT)
            setOnRefreshListener {
                pendingManualRefresh = true
                model.updateAppList(force = true, immediateIndicator = true)
            }
            applyDefaultInsetter { marginRelative(isRtl, start = !isLandscape, end = true) }
        }
        b.homeRefreshHalo.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        observeRefreshState()
        return b.root
    }

    private fun observeRefreshState() {
        model.isRefreshing.observe(viewLifecycleOwner) {
            updateLoadingIndicators()
        }
        model.isInitialLoading.observe(viewLifecycleOwner) {
            updateLoadingIndicators()
        }
        lastAppsVersion = if (model.apps.value != null) AppsViewModel.currentCacheVersion() else -1L
        model.apps.observe(viewLifecycleOwner) {
            val version = AppsViewModel.currentCacheVersion()
            val wasManualRefresh = pendingManualRefresh
            pendingManualRefresh = false
            if (wasManualRefresh || version != lastAppsVersion) {
                lastAppsVersion = version
                if (wasManualRefresh) {
                    AppIconCache.clearLabels()
                }
                updateCurrentList(rebindAll = wasManualRefresh)
            }
            model.finishRefreshing()
        }
    }

    private fun updateLoadingIndicators() {
        val b = _binding ?: return
        val isManualRefresh = (model.isRefreshing.value == true ||
            (pendingManualRefresh && model.isInitialLoading.value == true)) &&
            model.isBatchRunning.value != true
        if (!isManualRefresh && b.refresh.isRefreshing) {
            b.refresh.isRefreshing = false
        }
        syncPullHaloIndicator()
    }

    private fun syncPullHaloIndicator() {
        val b = _binding ?: return
        val isManualRefresh = (model.isRefreshing.value == true ||
            (pendingManualRefresh && model.isInitialLoading.value == true)) &&
            model.isBatchRunning.value != true
        if (isManualRefresh) {
            val topOffsetPx = 16f * resources.displayMetrics.density
            if (!b.homeRefreshHalo.isVisible) b.homeRefreshHalo.isVisible = true
            if (b.homeRefreshHalo.translationY != topOffsetPx) {
                b.homeRefreshHalo.translationY = topOffsetPx
            }
            if (b.homeRefreshHalo.scaleX != 1f) {
                b.homeRefreshHalo.scaleX = 1f
                b.homeRefreshHalo.scaleY = 1f
            }
        } else {
            if (b.homeRefreshHalo.isVisible) b.homeRefreshHalo.isVisible = false
        }
    }

    override fun onResume() {
        super.onResume()
        val b = _binding ?: return
        if (!isAdded || !isResumed) return
        val act = mainActivityOrNull() ?: return
        model.refreshIfStale()
        updateCurrentList()
        updateBarTitle()
        act.appbar.setLiftOnScrollTargetView(b.recyclerView)
        tabs?.let { tabLayout ->
            tabLayout.getTabAt(tabLayout.selectedTabPosition)?.view?.setOnLongClickListener {
                if (isAdded && isResumed) showTagDialog()
                true
            }
        }
        act.fab.setOnClickListener {
            if (!isAdded || _binding == null) return@setOnClickListener
            setListFrozen(true, pagerAdapter.currentList.filterNot { HailData.isWhitelisted(it.packageName) })
        }
        act.fab.setOnLongClickListener {
            if (!isAdded || _binding == null) return@setOnLongClickListener true
            setListFrozen(true)
            true
        }
    }

    override fun onPause() {
        mainActivityOrNull()?.fab?.removeCallbacks(showFabRunnable)
        super.onPause()
    }

    private fun updateCurrentList(rebindAll: Boolean = false) {
        val b = _binding ?: return
        HailData.checkedList.filter {
            if (query.isEmpty()) tag?.second?.let { tagId -> tagId in it.tagIdList } ?: false
            else ((HailData.nineKeySearch && NineKeySearch.search(
                query, it.packageName, it.name.toString()
            )) || FuzzySearch.search(it.packageName, query) || FuzzySearch.search(
                it.name.toString(), query
            ) || PinyinSearch.searchPinyinAll(it.name.toString(), query))
        }.sortedWith(NameComparator).let {
            b.empty.isVisible = it.isEmpty()
            pagerAdapter.submitList(it) {
                if (rebindAll && isAdded && _binding != null) {
                    pagerAdapter.notifyDataSetChanged()
                }
            }
            app.setAutoFreezeService()
        }
    }

    private fun updateBarTitle() {
        val act = mainActivityOrNull() ?: return
        act.supportActionBar?.title =
            if (multiselect) getString(R.string.msg_selected, selectedList.size.toString())
            else getString(R.string.app_name)
    }

    override fun onItemClick(info: AppInfo) {
        if (multiselect) {
            if (info in selectedList) selectedList.remove(info)
            else selectedList.add(info)
            updateCurrentList()
            updateBarTitle()
            return
        }
        if (info.applicationInfo == null) {
            Snackbar.make(activity.fab, R.string.app_not_installed, Snackbar.LENGTH_LONG)
                .setAction(R.string.action_remove_home) { removeCheckedApp(info.packageName) }.show()
            return
        }
        launchApp(info.packageName)
    }

    override fun onItemLongClick(info: AppInfo): Boolean {
        if (info.applicationInfo == null && (!multiselect || info !in selectedList)) {
            exportToClipboard(listOf(info))
            return true
        }
        if (info in selectedList) {
            onMultiSelect()
            return true
        }
        val pkg = info.packageName
        val frozen = AppManager.isAppFrozen(pkg)
        val action = getString(if (frozen) R.string.action_unfreeze else R.string.action_freeze)
        MaterialAlertDialogBuilder(activity).setTitle(info.name).setItems(
            resources.getStringArray(R.array.home_action_entries).filter {
                (it != getString(R.string.action_freeze) || !frozen) && (it != getString(R.string.action_unfreeze) || frozen) && (it != getString(
                    R.string.action_pin
                ) || !info.pinned) && (it != getString(R.string.action_unpin) || info.pinned) && (it != getString(
                    R.string.action_whitelist
                ) || !info.whitelisted) && (it != getString(R.string.action_remove_whitelist) || info.whitelisted) && (it != getString(
                    R.string.action_unfreeze_remove_home
                ) || frozen)
            }.toTypedArray()
        ) { _, which ->
            when (which) {
                0 -> launchApp(pkg)
                1 -> setListFrozen(!frozen, listOf(info))
                2 -> {
                    val values = resources.getIntArray(R.array.deferred_task_values)
                    val entries = arrayOfNulls<String>(values.size)
                    values.forEachIndexed { i, it ->
                        entries[i] = resources.getQuantityString(R.plurals.deferred_task_entry, it, it)
                    }
                    MaterialAlertDialogBuilder(activity).setTitle(R.string.action_deferred_task)
                        .setItems(entries) { _, i ->
                            HWork.setDeferredFrozen(pkg, !frozen, values[i].toLong())
                            Snackbar.make(
                                activity.fab, resources.getQuantityString(
                                    R.plurals.msg_deferred_task, values[i], values[i], action, info.name
                                ), Snackbar.LENGTH_INDEFINITE
                            ).setAction(R.string.action_undo) { HWork.cancelWork(pkg) }.show()
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }

                3 -> {
                    info.pinned = !info.pinned
                    HailData.saveApps()
                    updateCurrentList()
                }

                4 -> {
                    HailData.setWhitelisted(pkg, !HailData.isWhitelisted(pkg))
                    updateCurrentList()
                }

                5 -> tagDialog(info)

                6 -> tabs?.takeIf { it.tabCount > 1 }?.let {
                    MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.action_unfreeze_tag)
                        .setItems(HailData.tags.map { it.first }.toTypedArray()) { _, index ->
                            HShortcuts.addPinShortcut(
                                info,
                                pkg,
                                info.name,
                                HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg).addTag(HailData.tags[index].first)
                            )
                        }.setPositiveButton(R.string.action_skip) { _, _ ->
                            HShortcuts.addPinShortcut(
                                info, pkg, info.name, HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                            )
                        }.setNegativeButton(android.R.string.cancel, null).show()
                } ?: HShortcuts.addPinShortcut(
                    info, pkg, info.name, HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                )

                7 -> exportToClipboard(listOf(info))
                8 -> removeCheckedApp(pkg)
                9 -> {
                    setListFrozen(false, listOf(info), false)
                    if (!AppManager.isAppFrozen(pkg)) removeCheckedApp(pkg)
                }
            }
        }.setNeutralButton(R.string.action_inspect) { dialog, _ ->
            dialog.dismiss()
            openAppDetails(pkg)
        }.setNegativeButton(android.R.string.cancel, null).show()
        return true
    }

    private fun openAppDetails(packageName: String) {
        val act = mainActivityOrNull() ?: return
        if (!isAdded || view == null || parentFragmentManager.isStateSaved || act.supportFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 500L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_home) return
        lastNavTime = now
        runCatching {
            navController.navigate(
                R.id.nav_apps,
                null,
                NavOptions.Builder()
                    .setLaunchSingleTop(true)
                    .setPopUpTo(R.id.nav_home, false, true)
                    .build()
            )
            if (navController.currentDestination?.id == R.id.nav_apps) {
                navController.navigate(
                    R.id.nav_details,
                    bundleOf("packageName" to packageName)
                )
            }
        }
    }

    private fun tagDialog(info: AppInfo) {
        val checkedItems = BooleanArray(HailData.tags.size) { index ->
            HailData.tags[index].second in info.tagIdList
        }
        MaterialAlertDialogBuilder(activity).setTitle(R.string.action_tag_set).setMultiChoiceItems(
            HailData.tags.map { it.first }.toTypedArray(), checkedItems
        ) { _, index, isChecked ->
            checkedItems[index] = isChecked
        }.setPositiveButton(android.R.string.ok) { _, _ ->
            info.tagIdList.clear()
            checkedItems.forEachIndexed { index, checked ->
                if (checked) info.tagIdList.add(HailData.tags[index].second)
            }
            if (info.tagIdList.isEmpty()) {
                removeCheckedApp(info.packageName, false)
            }
            HailData.saveApps()
            updateCurrentList()
        }.setNeutralButton(R.string.action_tag_add) { _, _ ->
            showTagDialog(listOf(info))
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun deselect(update: Boolean = true) {
        selectedList.clear()
        if (!update) return
        updateCurrentList()
        updateBarTitle()
    }

    private fun onMultiSelect() {
        MaterialAlertDialogBuilder(activity).setTitle(
            getString(
                R.string.msg_selected, selectedList.size.toString()
            )
        ).setItems(
            intArrayOf(
                R.string.action_freeze,
                R.string.action_unfreeze,
                R.string.action_tag_set,
                R.string.action_export_clipboard,
                R.string.action_remove_home,
                R.string.action_unfreeze_remove_home
            ).map { getString(it) }.toTypedArray()
        ) { _, which ->
            when (which) {
                0 -> {
                    setListFrozen(true, selectedList, false)
                    deselect()
                }

                1 -> {
                    setListFrozen(false, selectedList, false)
                    deselect()
                }

                2 -> triStateTagDialog()

                3 -> {
                    exportToClipboard(selectedList)
                    deselect()
                }

                4 -> {
                    selectedList.forEach { removeCheckedApp(it.packageName, false) }
                    HailData.saveApps()
                    deselect()
                }

                5 -> {
                    setListFrozen(false, selectedList, false)
                    selectedList.forEach {
                        if (!AppManager.isAppFrozen(it.packageName)) removeCheckedApp(it.packageName, false)
                    }
                    HailData.saveApps()
                    deselect()
                }
            }
        }.setNegativeButton(R.string.action_deselect) { _, _ ->
            deselect()
        }.setNeutralButton(R.string.action_select_all) { _, _ ->
            selectedList.addAll(pagerAdapter.currentList.filterNot { it in selectedList })
            updateCurrentList()
            updateBarTitle()
            onMultiSelect()
        }.show()
    }

    private fun triStateTagDialog() {
        val initialStates = Array(HailData.tags.size) { index ->
            val tagId = HailData.tags[index].second
            when (selectedList.count { tagId in it.tagIdList }) {
                selectedList.size -> ToggleableState.On
                0 -> ToggleableState.Off
                else -> ToggleableState.Indeterminate
            }
        }
        val states = mutableStateListOf(*initialStates)
        MaterialAlertDialogBuilder(activity).setTitle(R.string.action_tag_set).setView(ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { AppTheme { TriStateTagList(initialStates, states) } }
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            selectedList.forEach {
                states.forEachIndexed { index, state ->
                    val tagId = HailData.tags[index].second
                    when (state) {
                        ToggleableState.On -> {
                            if (tagId !in it.tagIdList) it.tagIdList.add(tagId)
                        }

                        ToggleableState.Off -> it.tagIdList.remove(tagId)
                        ToggleableState.Indeterminate -> {}
                    }
                }
                if (it.tagIdList.isEmpty()) removeCheckedApp(it.packageName, false)
            }
            HailData.saveApps()
            deselect()
        }.setNeutralButton(R.string.action_tag_add) { _, _ ->
            showTagDialog(selectedList)
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    @Composable
    private fun TriStateTagList(initialStates: Array<ToggleableState>, states: MutableList<ToggleableState>) = Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        HailData.tags.forEachIndexed { index, tag ->
            Row(modifier = Modifier.fillMaxWidth().clickable {
                states[index] = if (initialStates[index] == ToggleableState.Indeterminate) when (states[index]) {
                    ToggleableState.On -> ToggleableState.Off
                    ToggleableState.Off -> ToggleableState.Indeterminate
                    ToggleableState.Indeterminate -> ToggleableState.On
                }
                else if (states[index] == ToggleableState.On) ToggleableState.Off
                else ToggleableState.On
            }.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TriStateCheckbox(
                    state = states[index],
                    onClick = null,
                    colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.secondary)
                )
                Spacer(modifier = Modifier.width(24.dp))
                Text(
                    text = tag.first,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
    }

    private fun launchApp(packageName: String) {
        if (AppManager.isAppFrozen(packageName) && AppManager.setAppFrozen(packageName, false)) {
            updateCurrentList()
        }
        if (HailData.workingMode == HailData.MODE_ISLAND_HIDE) {
            HIsland.ensureLaunchIntentExists(packageName)
        }
        app.packageManager.getLaunchIntentForPackage(packageName)?.let {
            HShortcuts.addDynamicShortcut(packageName)
            startActivity(it)
        } ?: HUI.showToast(R.string.activity_not_found)
    }

    private fun setListFrozen(
        frozen: Boolean, list: List<AppInfo> = HailData.checkedList, updateList: Boolean = true
    ) {
        if (HailData.workingMode == HailData.MODE_DEFAULT) {
            MaterialAlertDialogBuilder(activity).setMessage(R.string.msg_guide)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        } else if (HailData.workingMode.startsWith(HailData.SHIZUKU) && !HDaemon.isReady) {
            HUI.showToast(
                HDaemon.getUnavailableReason(activity) ?: getString(R.string.permission_denied),
                isLengthLong = true
            )
            return
        } else if (HailData.workingMode == HailData.MODE_SHIZUKU_HIDE) {
            runCatching { HDaemon.isRoot }.onSuccess {
                if (!it) {
                    MaterialAlertDialogBuilder(activity).setMessage(R.string.shizuku_hide_adb)
                        .setPositiveButton(android.R.string.ok, null).show()
                    return
                }
            }
        }
        val filtered = list.filter { AppManager.isAppFrozen(it.packageName) != frozen }
        when (AppManager.setListFrozen(frozen, *filtered.toTypedArray())) {
            null -> HUI.showToast(R.string.permission_denied)
            else -> {
                if (updateList) updateCurrentList()
            }
        }
    }

    private fun showTagDialog(list: List<AppInfo>? = null) {
        val tabLayout = tabs ?: return  // The view has been destroyed; return directly.
        val homeAdapter = adapter ?: return

        val binding = DialogInputBinding.inflate(layoutInflater)
        binding.inputLayout.setHint(R.string.tag)
        list ?: binding.editText.setText(tag?.first ?: "")
        MaterialAlertDialogBuilder(activity).setTitle(if (list != null) R.string.action_tag_add else R.string.action_tag_set)
            .setView(binding.root).setPositiveButton(android.R.string.ok) { _, _ ->
                val tagName = binding.editText.text.toString()
                val tagId = tagName.hashCode()
                if (HailData.tags.any { it.first == tagName || it.second == tagId }) return@setPositiveButton
                if (list != null) { // Add tag
                    HailData.tags.add(tagName to tagId)
                    homeAdapter.notifyItemInserted(homeAdapter.itemCount - 1)
                    if (query.isEmpty() && tabLayout.tabCount == 2) tabLayout.isVisible = true
                    if (list == selectedList) triStateTagDialog() else tagDialog(list.first())
                } else { // Rename tag
                    val position = tabLayout.selectedTabPosition
                    val defaultTab = position == 0
                    val oldTagId = HailData.tags[position].second
                    HailData.tags[position] = tagName to if (defaultTab) 0 else tagId
                    if (!defaultTab) {
                        pagerAdapter.currentList.forEach {
                            val index = it.tagIdList.indexOf(oldTagId)
                            if (index != -1) it.tagIdList[index] = tagId
                        }
                        HailData.saveApps()
                    }
                    homeAdapter.notifyItemChanged(position)
                }
                HailData.saveTags()
            }.apply {
                val position = tabLayout.selectedTabPosition
                if (list != null || position == 0) return@apply
                setNeutralButton(R.string.action_tag_remove) { _, _ ->
                    val tagIdToRemove = HailData.tags[position].second
                    pagerAdapter.currentList.forEach {
                        if (it.tagIdList.remove(tagIdToRemove) && it.tagIdList.isEmpty()) {
                            removeCheckedApp(it.packageName, false)
                        }
                    }
                    HailData.tags.removeAt(position)
                    homeAdapter.notifyItemRemoved(position)
                    if (tabLayout.tabCount == 1) tabLayout.isVisible = false
                    HailData.saveApps()
                    HailData.saveTags()
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun exportToClipboard(list: List<AppInfo>) {
        if (list.isEmpty()) return
        HUI.copyText(if (list.size > 1) JSONArray().run {
            list.forEach { put(it.packageName) }
            toString()
        } else list[0].packageName)
        HUI.showToast(
            R.string.msg_exported, if (list.size > 1) list.size.toString() else list[0].name
        )
    }

    private fun importFromClipboard() = runCatching {
        val str = HUI.pasteText() ?: throw IllegalArgumentException()
        val json = if (str.contains('[')) JSONArray(
            str.substring(
                str.indexOf('[')..str.indexOf(']', str.indexOf('['))
            )
        )
        else JSONArray().put(str)
        var i = 0
        for (index in 0 until json.length()) {
            val pkg = json.getString(index)
            if (HPackages.getApplicationInfoOrNull(pkg) != null && !HailData.isChecked(pkg)) {
                HailData.addCheckedApp(pkg, tag?.second ?: 0, false)
                i++
            }
        }
        if (i > 0) {
            HailData.saveApps()
            updateCurrentList()
        }
        HUI.showToast(getString(R.string.msg_imported, i.toString()))
    }

    private suspend fun importFrozenApp() = withContext(Dispatchers.IO) {
        HPackages.getInstalledApplications().map { it.packageName }
            .filter { AppManager.isAppFrozen(it) && !HailData.isChecked(it) }
            .onEach { HailData.addCheckedApp(it, tag?.second ?: 0, false) }.size
    }

    private fun removeCheckedApp(packageName: String, saveApps: Boolean = true) {
        HailData.removeCheckedApp(packageName, saveApps)
        if (saveApps) updateCurrentList()
    }

    private fun MenuItem.updateIcon() {
        val toolbar = mainActivityOrNull()?.takeIf { isAdded }?.findViewById<View?>(R.id.toolbar)
        toolbar ?: return
        icon?.setTint(
            MaterialColors.getColor(
                toolbar,
                if (multiselect) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface
            )
        )
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_multiselect -> {
                multiselect = !multiselect
                item.updateIcon()
                if (multiselect) {
                    updateBarTitle()
                    HUI.showToast(R.string.tap_to_select)
                } else deselect()
            }

            R.id.action_freeze_current -> setListFrozen(true, pagerAdapter.currentList.filterNot { HailData.isWhitelisted(it.packageName) })

            R.id.action_unfreeze_current -> setListFrozen(false, pagerAdapter.currentList)
            R.id.action_freeze_all -> setListFrozen(true)
            R.id.action_unfreeze_all -> setListFrozen(false)
            R.id.action_freeze_non_whitelisted -> setListFrozen(true, HailData.checkedList.filterNot { HailData.isWhitelisted(it.packageName) })

            R.id.action_import_clipboard -> importFromClipboard()
            R.id.action_import_frozen -> viewLifecycleOwner.lifecycleScope.launch {
                val size = importFrozenApp()
                if (!isAdded || _binding == null) return@launch
                if (size > 0) {
                    HailData.saveApps()
                    updateCurrentList()
                }
                HUI.showToast(getString(R.string.msg_imported, size.toString()))
            }

            R.id.action_export_current -> exportToClipboard(pagerAdapter.currentList)
            R.id.action_export_all -> exportToClipboard(HailData.checkedList)
        }
        return false
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_home, menu)
        val searchView = menu.findItem(R.id.action_search)?.actionView as? SearchView
        if (searchView != null) {
            if (HailData.nineKeySearch) {
                val editText = searchView.findViewById<EditText>(androidx.appcompat.R.id.search_src_text)
                editText?.inputType = InputType.TYPE_CLASS_PHONE
            }
            searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                private var inited = false
                override fun onQueryTextChange(newText: String): Boolean {
                    if (inited) {
                        query = newText
                        tabs?.run {
                            isVisible = query.isEmpty() && tabCount > 1
                        }
                        updateCurrentList()
                    } else inited = true
                    return true
                }

                override fun onQueryTextSubmit(query: String): Boolean = true
            })
        }
        menu.findItem(R.id.action_multiselect)?.updateIcon()
    }

    override fun onDestroyView() {
        pendingManualRefresh = false
        _binding?.recyclerView?.let {
            it.clearOnScrollListeners()
            it.adapter = null
        }
        mainActivityOrNull()?.fab?.let { fab ->
            fab.removeCallbacks(showFabRunnable)
            fab.setOnClickListener(null)
            fab.setOnLongClickListener(null)
        }
        pagerAdapter.onDestroy()
        super.onDestroyView()
        _binding = null
    }
}