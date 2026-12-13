package com.sanctum.tower.ui.main

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.MenuCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavOptions
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.setupActionBarWithNavController
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.navigation.NavigationBarView
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.ActivityMainBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.marginRelative
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.frulink.network.FruLinkManager
import com.sanctum.tower.frulink.ui.FruLinkFragment
import com.sanctum.tower.services.VeritasQSTileService
import com.sanctum.tower.ui.terminal.TerminalActivity
import com.sanctum.tower.utils.HPolicy
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import com.sanctum.tower.views.BackdropCoordinatorLayout
import com.sanctum.tower.views.BottomDockBackdropView
import com.sanctum.tower.views.DaemonScrollStageLayout
import com.sanctum.tower.views.FloatingGlassDockLayout
import com.sanctum.tower.views.FruLinkScrollStageLayout
import com.sanctum.tower.views.SanctumStageRootLayout
import com.sanctum.tower.vpn.service.SanctumVpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class MainActivity : AppCompatActivity(), NavController.OnDestinationChangedListener {
    lateinit var fab: ExtendedFloatingActionButton
    lateinit var appbar: AppBarLayout
    private var lastNavTapTime = 0L
    private var dockBackdropView: BottomDockBackdropView? = null
    private var bottomNavBar: NavigationBarView? = null
    private var navRailBar: NavigationBarView? = null
    private var bottomDockContainer: View? = null
    private var mainScrollPage: View? = null
    private var daemonScrollPage: DaemonScrollStageLayout? = null
    private var daemonScrollOffsetPx: Float = 0f
    private var dragStartOffsetPx: Float = 0f
    private var isDraggingDock: Boolean = false
    private var isDraggingStageExit: Boolean = false
    private var daemonScrollAnimator: ValueAnimator? = null
    private var frulinkScrollPage: FruLinkScrollStageLayout? = null
    private var frulinkScrollOffsetPx: Float = 0f
    private var frulinkDragStartOffsetPx: Float = 0f
    private var isDraggingFruLinkEdge: Boolean = false
    private var isDraggingFruLinkExit: Boolean = false
    private var frulinkScrollAnimator: ValueAnimator? = null
    private var frulinkHeaderBtnContainer: View? = null
    private var frulinkUnreadDot: View? = null
    private var reopenDaemonAfterClients: Boolean = false
    private var contentMainContainer: View? = null
    private var savedScrollingBehavior: CoordinatorLayout.Behavior<*>? = null
    private var lastSelectedTabId: Int = R.id.nav_home
    private var pendingOpenMirage: Boolean = false
    private var pendingOpenDaemon: Boolean = false
    private var pendingOpenDimmer: Boolean = false
    private var pendingOpenFruLink: Boolean = false
    private var pendingFruLinkRoomId: String? = null

    companion object {
        const val EXTRA_OPEN_DAEMON = "com.sanctum.tower.EXTRA_OPEN_DAEMON"
        const val EXTRA_OPEN_DIMMER = "com.sanctum.tower.EXTRA_OPEN_DIMMER"
        const val EXTRA_OPEN_FRULINK = "com.sanctum.tower.EXTRA_OPEN_FRULINK"
        const val EXTRA_OPEN_FRULINK_ROOM_ID = "com.sanctum.tower.EXTRA_OPEN_FRULINK_ROOM_ID"
    }

    var isImmersiveBrowserMode: Boolean = false
        private set

    private val _bottomDockClearance = MutableStateFlow(0)
    val bottomDockClearance: StateFlow<Int> = _bottomDockClearance.asStateFlow()

    private val _isDaemonStageOpen = MutableStateFlow(false)
    val isDaemonStageOpen: StateFlow<Boolean> = _isDaemonStageOpen.asStateFlow()

    private val _isFruLinkStageOpen = MutableStateFlow(false)
    val isFruLinkStageOpen: StateFlow<Boolean> = _isFruLinkStageOpen.asStateFlow()

    private val daemonBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            animateDaemonScrollTo(open = false)
        }
    }

    private val fruLinkBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            animateFruLinkScrollTo(open = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (handleQsTilePreferencesIntent(intent, finishAfterRoute = true)) return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        onBackPressedDispatcher.addCallback(this, daemonBackCallback)
        onBackPressedDispatcher.addCallback(this, fruLinkBackCallback)
        val binding = initView()
        applyFullscreen()
        consumeMirageIntent(intent)
        if (!HailData.biometricLogin || BiometricManager.from(this)
                .canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL) != BiometricManager.BIOMETRIC_SUCCESS
        ) return
        binding.root.isVisible = false
        val biometricPrompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    HUI.showToast(errString)
                    finishAndRemoveTask()
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    binding.root.isVisible = true
                }
            })
        val promptInfo = BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.action_biometric))
            .setSubtitle(getString(R.string.msg_biometric)).setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
        biometricPrompt.authenticate(promptInfo)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleQsTilePreferencesIntent(intent, finishAfterRoute = false)) return
        consumeMirageIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        applyFullscreen()
        dockBackdropView?.invalidateFromSource()
        navigateToMirageIfPending()
        SanctumVpnService.restoreDesiredSessionIfInterrupted(this)
        com.sanctum.tower.daemon.SanctumTowerManager.startAutoReattachIfEligible(this)
    }

    private fun handleQsTilePreferencesIntent(intent: Intent?, finishAfterRoute: Boolean): Boolean {
        if (HTarget.O && intent?.action == TileService.ACTION_QS_TILE_PREFERENCES) {
            val component = IntentCompat.getParcelableExtra(
                intent,
                Intent.EXTRA_COMPONENT_NAME,
                ComponentName::class.java
            )
            if (component?.className == VeritasQSTileService::class.java.name) {
                startActivity(
                    Intent(this, TerminalActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                )
                if (finishAfterRoute) finish()
                return true
            }
        }
        return false
    }

    private fun consumeMirageIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(SanctumVpnService.EXTRA_OPEN_MIRAGE, false) == true) {
            intent.removeExtra(SanctumVpnService.EXTRA_OPEN_MIRAGE)
            pendingOpenMirage = true
            navigateToMirageIfPending()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_DAEMON, false) == true) {
            intent.removeExtra(EXTRA_OPEN_DAEMON)
            pendingOpenDaemon = true
            navigateToMirageIfPending()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_DIMMER, false) == true) {
            intent.removeExtra(EXTRA_OPEN_DIMMER)
            pendingOpenDimmer = true
            navigateToMirageIfPending()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_FRULINK, false) == true) {
            intent.removeExtra(EXTRA_OPEN_FRULINK)
            pendingFruLinkRoomId = intent.getStringExtra(EXTRA_OPEN_FRULINK_ROOM_ID)
            intent.removeExtra(EXTRA_OPEN_FRULINK_ROOM_ID)
            pendingOpenFruLink = true
            navigateToMirageIfPending()
        }
    }

    private fun navigateToMirageIfPending() {
        if ((!pendingOpenMirage && !pendingOpenDaemon && !pendingOpenDimmer && !pendingOpenFruLink) ||
            supportFragmentManager.isStateSaved
        ) return
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        val navController = navHostFragment?.navController ?: return
        if (pendingOpenMirage) {
            pendingOpenMirage = false
            if (navController.currentDestination?.id != R.id.nav_vpn) {
                val options = NavOptions.Builder()
                    .setLaunchSingleTop(true)
                    .setPopUpTo(
                        navController.graph.findStartDestination().id,
                        inclusive = false,
                        saveState = true
                    )
                    .build()
                runCatching { navController.navigate(R.id.nav_vpn, null, options) }
            }
        }
        if (pendingOpenDaemon) {
            pendingOpenDaemon = false
            openSanctumDaemonScreen()
        }
        if (pendingOpenDimmer) {
            pendingOpenDimmer = false
            if (navController.currentDestination?.id != R.id.nav_dimmer_settings) {
                runCatching { navController.navigate(R.id.nav_dimmer_settings) }
            }
        }
        if (pendingOpenFruLink) {
            pendingOpenFruLink = false
            val targetRoom = pendingFruLinkRoomId
            pendingFruLinkRoomId = null
            openFruLinkStage(targetRoom)
        }
        syncTabSelection(navController.currentDestination?.id)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()
    }

    fun setImmersiveBrowserMode(enabled: Boolean) {
        if (isImmersiveBrowserMode == enabled) return
        isImmersiveBrowserMode = enabled
        appbar.isVisible = !enabled
        bottomDockContainer?.isVisible = !enabled
        navRailBar?.isVisible = !enabled
        contentMainContainer?.let { container ->
            (container.layoutParams as? CoordinatorLayout.LayoutParams)?.let { lp ->
                lp.behavior = if (enabled) null else (savedScrollingBehavior ?: AppBarLayout.ScrollingViewBehavior())
                container.layoutParams = lp
            }
            container.requestLayout()
            ViewCompat.requestApplyInsets(container)
        }
        appbar.parent?.requestLayout()
        applyFullscreen()
    }

    fun applyFullscreen(enabled: Boolean = HailData.fullscreen || isImmersiveBrowserMode) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun initView() = ActivityMainBinding.inflate(layoutInflater).apply {
        setContentView(root)
        setSupportActionBar(appBarMain.toolbar)
        fab = appBarMain.fab
        appbar = appBarMain.appBarLayout

        bottomNavBar = bottomNav
        navRailBar = navRail
        this@MainActivity.bottomDockContainer = bottomDockContainer
        contentMainContainer = appBarMain.contentMain.root
        savedScrollingBehavior =
            (appBarMain.contentMain.root.layoutParams as? CoordinatorLayout.LayoutParams)?.behavior
                ?: AppBarLayout.ScrollingViewBehavior()

        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        val navController = navHostFragment?.navController
        if (navController != null) {
            navController.addOnDestinationChangedListener(this@MainActivity)
            val appBarConfiguration = AppBarConfiguration.Builder(
                R.id.nav_home, R.id.nav_apps, R.id.nav_settings, R.id.nav_about
            ).build()
            setupActionBarWithNavController(navController, appBarConfiguration)
            bottomNav?.setupDebouncedTabNavigation(navController)
            navRail?.setupDebouncedTabNavigation(navController)
            syncTabSelection(navController.currentDestination?.id)
        }

        val isRtl = isRtl
        val isLandscape = isLandscape
        appBarMain.appBarLayout.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, top = true)
        }
        bottomNav?.let { nav ->
            // Prevent Material BottomNavigationView from double-padding bottom system insets inside floating dock
            ViewCompat.setOnApplyWindowInsetsListener(nav) { _, insets -> insets }
        }
        val baseFabMargin = resources.getDimensionPixelSize(R.dimen.fab_margin)
        dockBackdropView = bottomDockBackdrop
        this@MainActivity.mainScrollPage = mainScrollPage
        this@MainActivity.daemonScrollPage = daemonScrollPage
        this@MainActivity.frulinkScrollPage = frulinkScrollPage
        frulinkHeaderBtnContainer = appBarMain.frulinkHeaderBtnContainer
        frulinkUnreadDot = appBarMain.frulinkUnreadDot
        appBarMain.btnFrulinkOpen?.setOnClickListener {
            openFruLinkStage()
        }
        setupDaemonScrollStage(
            rootGroup = root as ViewGroup,
            dockLayout = bottomDockContainer as? FloatingGlassDockLayout,
            stageLayout = daemonScrollPage
        )
        setupFruLinkScrollStage(
            rootLayout = root as? SanctumStageRootLayout,
            stageLayout = frulinkScrollPage
        )
        daemonPullHandle?.setOnClickListener {
            openSanctumDaemonScreen()
        }
        navRail?.headerView?.findViewById<View>(R.id.nav_rail_daemon_trigger)?.setOnClickListener {
            openSanctumDaemonScreen()
        }
        navRail?.headerView?.findViewById<View>(R.id.nav_rail_frulink_trigger)?.setOnClickListener {
            openFruLinkStage()
        }
        lifecycleScope.launch {
            FruLinkManager.uiState.collect { state ->
                val totalUnread = state.unreadByRoom.values.sum()
                frulinkUnreadDot?.isVisible = totalUnread > 0
            }
        }
        bottomDockContainer?.let { dock ->
            dock.applyDefaultInsetter { marginRelative(isRtl, start = true, end = true, bottom = true) }
            val rootGroup = root as ViewGroup
            val backdropHost = (mainScrollPage as? ViewGroup) ?: rootGroup
            val sourceLayout = appBarMain.root as? BackdropCoordinatorLayout
            if (sourceLayout != null) {
                bottomDockBackdrop?.bindBackdropTarget(backdropHost, dock, sourceLayout)
            }
            dock.addOnLayoutChangeListener { _, _, top, _, _, _, _, _, _ ->
                val clearance = if (!isLandscape && rootGroup.height > 0 && dock.isVisible) {
                    (rootGroup.height - top).coerceAtLeast(0)
                } else 0
                if (_bottomDockClearance.value != clearance) {
                    _bottomDockClearance.value = clearance
                }
                if (!isLandscape) {
                    fab.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                        val targetBottom = baseFabMargin + clearance
                        if (bottomMargin != targetBottom) {
                            bottomMargin = targetBottom
                        }
                    }
                }
            }
        }
        navRail?.applyDefaultInsetter { paddingRelative(isRtl, start = true, top = true, bottom = true) }
        fab.applyDefaultInsetter { marginRelative(isRtl, end = true, bottom = isLandscape) }

        if (HTarget.S) {
            appBarMain.appBarLayout.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            bottomDockContainer?.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            bottomNav?.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            navRail?.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            fab.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
            haloMotif.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE
        }
    }

    private fun NavigationBarView.setupDebouncedTabNavigation(navController: NavController) {
        setOnItemSelectedListener { item -> handleTabTap(navController, item.itemId) }
        setOnItemReselectedListener { item -> handleTabTap(navController, item.itemId) }
    }

    private fun handleTabTap(navController: NavController, itemId: Int): Boolean {
        val currentId = navController.currentDestination?.id
        if (supportFragmentManager.isStateSaved) {
            syncTabSelection(currentId)
            return false
        }
        if (currentId == itemId) {
            syncTabSelection(currentId)
            return true
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTapTime < 300L) {
            syncTabSelection(currentId)
            return false
        }
        lastNavTapTime = now
        val options = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setRestoreState(true)
            .setPopUpTo(
                navController.graph.findStartDestination().id,
                inclusive = false,
                saveState = true
            )
            .build()
        val navigated = runCatching {
            navController.navigate(itemId, null, options)
            true
        }.getOrDefault(false)

        syncTabSelection(navController.currentDestination?.id)
        return navController.currentDestination?.id == itemId
    }

    private fun resolveTabForDestination(destinationId: Int?): Int = when (destinationId) {
        R.id.nav_home -> R.id.nav_home
        R.id.nav_apps,
        R.id.nav_apps_with_trackers,
        R.id.nav_debloat,
        R.id.nav_usage,
        R.id.nav_one_click,
        R.id.nav_dimmer_settings,
        R.id.nav_details,
        R.id.nav_running,
        R.id.nav_auto_click,
        R.id.nav_autoclick_counters,
        R.id.nav_autoclick_event,
        R.id.nav_autoclick_regular,
        R.id.nav_autoclick_smart -> R.id.nav_apps
        R.id.nav_settings,
        R.id.nav_vpn,
        R.id.nav_rules,
        R.id.nav_split_tunnel,
        R.id.nav_split_tunnel_apps,
        R.id.nav_split_tunnel_list,
        R.id.nav_browser,
        R.id.nav_neural_transfer,
        R.id.nav_storage_browser -> R.id.nav_settings
        R.id.nav_about -> R.id.nav_about
        else -> lastSelectedTabId
    }

    private fun syncTabSelection(destinationId: Int?) {
        val tabId = resolveTabForDestination(destinationId)
        lastSelectedTabId = tabId
        bottomNavBar?.menu?.findItem(tabId)?.isChecked = true
        navRailBar?.menu?.findItem(tabId)?.isChecked = true
    }

    override fun onSupportNavigateUp(): Boolean {
        if (supportFragmentManager.isStateSaved) return false
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        return runCatching {
            navHostFragment?.navController?.navigateUp() ?: super.onSupportNavigateUp()
        }.getOrDefault(false)
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menu?.let { MenuCompat.setGroupDividerEnabled(it, true) }
        return super.onCreateOptionsMenu(menu)
    }

    fun ownerRemoveDialog() {
        MaterialAlertDialogBuilder(this).setTitle(R.string.title_remove_owner).setMessage(R.string.msg_remove_owner)
            .setPositiveButton(R.string.action_continue) { _, _ ->
                HPolicy.setOrganizationName()
                HPolicy.removeDeviceOwner()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    fun hasDaemonScrollStage(): Boolean = daemonScrollPage != null

    private fun portraitStageHeight(): Float {
        val rootView = mainScrollPage?.parent as? View ?: window.decorView
        val h = rootView.height
        return (if (h > 0) h else resources.displayMetrics.heightPixels).toFloat().coerceAtLeast(1f)
    }

    private fun setDaemonScrollOffsetImmediate(offsetPx: Float) {
        val stage = daemonScrollPage ?: return
        val pageZero = mainScrollPage ?: return
        val h = portraitStageHeight()
        val clamped = offsetPx.coerceIn(0f, h)
        daemonScrollOffsetPx = clamped
        pageZero.translationY = -clamped
        if (clamped > 0.5f) {
            if (!stage.isVisible) stage.isVisible = true
            stage.translationY = h - clamped
        } else {
            stage.translationY = h
            if (stage.isVisible) stage.isVisible = false
        }
        val active = clamped > 0.5f
        if (_isDaemonStageOpen.value != active) {
            _isDaemonStageOpen.value = active
        }
        daemonBackCallback.isEnabled = clamped >= h * 0.5f
    }

    fun isStagePartiallyDragged(): Boolean {
        val h = portraitStageHeight()
        return hasDaemonScrollStage() && daemonScrollOffsetPx > 0.5f && daemonScrollOffsetPx < h - 0.5f
    }

    fun nudgeDaemonScrollBy(deltaUpPx: Float): Float {
        if (!hasDaemonScrollStage()) return 0f
        daemonScrollAnimator?.cancel()
        val h = portraitStageHeight()
        val before = daemonScrollOffsetPx
        val target = (before + deltaUpPx).coerceIn(0f, h)
        setDaemonScrollOffsetImmediate(target)
        return target - before
    }

    fun settleDaemonScrollFromFling(velocityY: Float) {
        if (!hasDaemonScrollStage()) return
        val h = portraitStageHeight()
        val density = resources.displayMetrics.density
        val shouldClose = when {
            velocityY >= 850f * density -> true
            velocityY <= -850f * density -> false
            else -> daemonScrollOffsetPx <= h * 0.78f
        }
        animateDaemonScrollTo(open = !shouldClose, velocityY = velocityY)
    }

    fun animateDaemonScrollTo(open: Boolean, velocityY: Float = 0f) {
        if (!hasDaemonScrollStage()) return
        if (open && _isFruLinkStageOpen.value) {
            setFruLinkScrollOffsetImmediate(0f)
        }
        daemonScrollAnimator?.cancel()
        val h = portraitStageHeight()
        val target = if (open) h else 0f
        val start = daemonScrollOffsetPx.coerceIn(0f, h)
        if (abs(target - start) < 0.5f) {
            setDaemonScrollOffsetImmediate(target)
            _isDaemonStageOpen.value = open
            daemonBackCallback.isEnabled = open
            return
        }
        val density = resources.displayMetrics.density
        val remainingFrac = (abs(target - start) / h).coerceIn(0f, 1f)
        val velFactor = (abs(velocityY) / (3200f * density)).coerceIn(0f, 0.55f)
        val durationMs = ((140f + 160f * remainingFrac) * (1f - velFactor))
            .toLong()
            .coerceIn(120L, 300L)

        var cancelled = false
        daemonScrollAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener { anim ->
                setDaemonScrollOffsetImmediate(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        setDaemonScrollOffsetImmediate(target)
                        _isDaemonStageOpen.value = open
                        daemonBackCallback.isEnabled = open
                    }
                    if (daemonScrollAnimator === animation) {
                        daemonScrollAnimator = null
                    }
                }
            })
            start()
        }
    }

    fun openDaemonClientsFromStage() {
        if (supportFragmentManager.isStateSaved) return
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        val navController = navHostFragment?.navController ?: return
        if (navController.currentDestination?.id == R.id.nav_daemon_clients) return
        if (hasDaemonScrollStage()) {
            reopenDaemonAfterClients = true
        }
        val options = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setEnterAnim(R.anim.slide_up_enter)
            .setExitAnim(R.anim.fade_hold)
            .setPopEnterAnim(R.anim.fade_hold)
            .setPopExitAnim(R.anim.slide_down_exit)
            .build()
        runCatching {
            navController.navigate(R.id.nav_daemon_clients, null, options)
        }.onFailure {
            reopenDaemonAfterClients = false
        }
    }

    private fun setupDaemonScrollStage(
        rootGroup: ViewGroup,
        dockLayout: FloatingGlassDockLayout?,
        stageLayout: DaemonScrollStageLayout?
    ) {
        if (stageLayout == null) return
        val density = resources.displayMetrics.density

        fun canStartDockScroll(): Boolean =
            !supportFragmentManager.isStateSaved &&
                !isImmersiveBrowserMode &&
                !isCurrentDestination(R.id.nav_daemon) &&
                !isCurrentDestination(R.id.nav_daemon_clients)

        rootGroup.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (daemonScrollAnimator?.isRunning == true || isDraggingDock || isDraggingStageExit) {
                return@addOnLayoutChangeListener
            }
            val h = portraitStageHeight()
            if (_isDaemonStageOpen.value) {
                if (abs(daemonScrollOffsetPx - h) > 1f) {
                    setDaemonScrollOffsetImmediate(h)
                }
            } else {
                stageLayout.translationY = h
                if (stageLayout.isVisible) stageLayout.isVisible = false
            }
        }

        dockLayout?.onCenterPullListener = object : FloatingGlassDockLayout.OnCenterPullListener {
            override fun onPullStart() {
                if (!canStartDockScroll()) return
                daemonScrollAnimator?.cancel()
                dragStartOffsetPx = daemonScrollOffsetPx
                isDraggingDock = true
            }

            override fun onPullProgress(dragUpPx: Float) {
                if (!isDraggingDock) return
                setDaemonScrollOffsetImmediate(dragStartOffsetPx + dragUpPx)
            }

            override fun onPullRelease(dragUpPx: Float, velocityY: Float) {
                if (!isDraggingDock) return
                isDraggingDock = false
                val h = portraitStageHeight()
                val shouldOpen = when {
                    velocityY <= -850f * density -> true
                    velocityY >= 850f * density -> false
                    else -> daemonScrollOffsetPx >= h * 0.22f
                }
                animateDaemonScrollTo(open = shouldOpen, velocityY = velocityY)
            }

            override fun onPullCancel() {
                if (!isDraggingDock) return
                isDraggingDock = false
                animateDaemonScrollTo(open = false)
            }
        }

        stageLayout.onStageExitPullListener = object : DaemonScrollStageLayout.OnStageExitPullListener {
            override fun onPullStart() {
                daemonScrollAnimator?.cancel()
                dragStartOffsetPx = daemonScrollOffsetPx
                isDraggingStageExit = true
            }

            override fun onPullProgress(dragDownPx: Float) {
                if (!isDraggingStageExit) return
                setDaemonScrollOffsetImmediate(dragStartOffsetPx - dragDownPx)
            }

            override fun onPullRelease(dragDownPx: Float, velocityY: Float) {
                if (!isDraggingStageExit) return
                isDraggingStageExit = false
                val h = portraitStageHeight()
                val shouldClose = when {
                    velocityY >= 850f * density -> true
                    velocityY <= -850f * density -> false
                    else -> dragDownPx >= h * 0.22f || daemonScrollOffsetPx <= h * 0.78f
                }
                animateDaemonScrollTo(open = !shouldClose, velocityY = velocityY)
            }

            override fun onPullCancel() {
                if (!isDraggingStageExit) return
                isDraggingStageExit = false
                animateDaemonScrollTo(open = true)
            }
        }
    }

    private fun fruLinkStageWidth(): Float {
        val rootView = mainScrollPage?.parent as? View ?: window.decorView
        val w = rootView.width
        return (if (w > 0) w else resources.displayMetrics.widthPixels).toFloat().coerceAtLeast(1f)
    }

    private fun setFruLinkScrollOffsetImmediate(offsetPx: Float) {
        val stage = frulinkScrollPage ?: return
        val w = fruLinkStageWidth()
        val clamped = offsetPx.coerceIn(0f, w)
        frulinkScrollOffsetPx = clamped
        mainScrollPage?.translationX = clamped
        if (clamped > 0.5f) {
            if (!stage.isVisible) stage.isVisible = true
            stage.translationX = clamped - w
        } else {
            stage.translationX = -w
            if (stage.isVisible) stage.isVisible = false
        }
        val active = clamped > 0.5f
        if (_isFruLinkStageOpen.value != active) {
            _isFruLinkStageOpen.value = active
        }
        fruLinkBackCallback.isEnabled = clamped >= w * 0.5f
    }

    fun animateFruLinkScrollTo(open: Boolean, velocityX: Float = 0f) {
        val stage = frulinkScrollPage ?: return
        if (open && _isDaemonStageOpen.value) {
            setDaemonScrollOffsetImmediate(0f)
        }
        frulinkScrollAnimator?.cancel()
        val w = fruLinkStageWidth()
        val target = if (open) w else 0f
        val start = frulinkScrollOffsetPx.coerceIn(0f, w)
        if (abs(target - start) < 0.5f) {
            setFruLinkScrollOffsetImmediate(target)
            _isFruLinkStageOpen.value = open
            fruLinkBackCallback.isEnabled = open
            return
        }
        val density = resources.displayMetrics.density
        val remainingFrac = (abs(target - start) / w).coerceIn(0f, 1f)
        val velFactor = (abs(velocityX) / (3200f * density)).coerceIn(0f, 0.55f)
        val durationMs = ((140f + 160f * remainingFrac) * (1f - velFactor))
            .toLong()
            .coerceIn(120L, 300L)

        var cancelled = false
        frulinkScrollAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener { anim ->
                setFruLinkScrollOffsetImmediate(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        setFruLinkScrollOffsetImmediate(target)
                        _isFruLinkStageOpen.value = open
                        fruLinkBackCallback.isEnabled = open
                    }
                    if (frulinkScrollAnimator === animation) {
                        frulinkScrollAnimator = null
                    }
                }
            })
            start()
        }
    }

    private fun setupFruLinkScrollStage(
        rootLayout: SanctumStageRootLayout?,
        stageLayout: FruLinkScrollStageLayout?
    ) {
        if (stageLayout == null) return
        val density = resources.displayMetrics.density

        fun canStartEdgeFruLink(): Boolean =
            !supportFragmentManager.isStateSaved &&
                !isImmersiveBrowserMode &&
                !_isDaemonStageOpen.value &&
                !_isFruLinkStageOpen.value &&
                !isCurrentDestination(R.id.nav_daemon) &&
                !isCurrentDestination(R.id.nav_daemon_clients)

        rootLayout?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (frulinkScrollAnimator?.isRunning == true || isDraggingFruLinkEdge || isDraggingFruLinkExit) {
                return@addOnLayoutChangeListener
            }
            val w = fruLinkStageWidth()
            if (_isFruLinkStageOpen.value) {
                if (abs(frulinkScrollOffsetPx - w) > 1f) {
                    setFruLinkScrollOffsetImmediate(w)
                }
            } else {
                stageLayout.translationX = -w
                if (stageLayout.isVisible) stageLayout.isVisible = false
            }
        }

        rootLayout?.onLeftEdgePullListener = object : SanctumStageRootLayout.OnLeftEdgePullListener {
            override fun canStartEdgePull(): Boolean = canStartEdgeFruLink()

            override fun onEdgePullStart() {
                if (!canStartEdgeFruLink()) return
                frulinkScrollAnimator?.cancel()
                frulinkDragStartOffsetPx = frulinkScrollOffsetPx
                isDraggingFruLinkEdge = true
            }

            override fun onEdgePullProgress(dragRightPx: Float) {
                if (!isDraggingFruLinkEdge) return
                setFruLinkScrollOffsetImmediate(frulinkDragStartOffsetPx + dragRightPx)
            }

            override fun onEdgePullRelease(dragRightPx: Float, velocityX: Float) {
                if (!isDraggingFruLinkEdge) return
                isDraggingFruLinkEdge = false
                val w = fruLinkStageWidth()
                val shouldOpen = when {
                    velocityX >= 850f * density -> true
                    velocityX <= -850f * density -> false
                    else -> frulinkScrollOffsetPx >= w * 0.22f
                }
                animateFruLinkScrollTo(open = shouldOpen, velocityX = velocityX)
            }

            override fun onEdgePullCancel() {
                if (!isDraggingFruLinkEdge) return
                isDraggingFruLinkEdge = false
                animateFruLinkScrollTo(open = false)
            }
        }

        stageLayout.onStageExitListener = object : FruLinkScrollStageLayout.OnHorizontalStageExitListener {
            override fun onPullStart() {
                frulinkScrollAnimator?.cancel()
                frulinkDragStartOffsetPx = frulinkScrollOffsetPx
                isDraggingFruLinkExit = true
            }

            override fun onPullProgress(dragLeftPx: Float) {
                if (!isDraggingFruLinkExit) return
                setFruLinkScrollOffsetImmediate(frulinkDragStartOffsetPx - dragLeftPx)
            }

            override fun onPullRelease(dragLeftPx: Float, velocityX: Float) {
                if (!isDraggingFruLinkExit) return
                isDraggingFruLinkExit = false
                val w = fruLinkStageWidth()
                val shouldClose = when {
                    velocityX <= -850f * density -> true
                    velocityX >= 850f * density -> false
                    else -> dragLeftPx >= w * 0.22f || frulinkScrollOffsetPx <= w * 0.78f
                }
                animateFruLinkScrollTo(open = !shouldClose, velocityX = velocityX)
            }

            override fun onPullCancel() {
                if (!isDraggingFruLinkExit) return
                isDraggingFruLinkExit = false
                animateFruLinkScrollTo(open = true)
            }
        }
    }

    fun openFruLinkStage(roomId: String? = null) {
        if (supportFragmentManager.isStateSaved) return
        val stage = frulinkScrollPage ?: return
        if (!roomId.isNullOrBlank()) {
            val fragment = supportFragmentManager.findFragmentById(R.id.frulink_fragment_container) as? FruLinkFragment
            fragment?.openRoomFromExternal(roomId)
        }
        if ((stage.parent as? View)?.width == 0) {
            stage.post { animateFruLinkScrollTo(open = true) }
        } else {
            animateFruLinkScrollTo(open = true)
        }
    }

    fun openSanctumDaemonScreen() {
        if (supportFragmentManager.isStateSaved) return
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        val navController = navHostFragment?.navController ?: return
        val stage = daemonScrollPage
        if (stage != null) {
            if (navController.currentDestination?.id == R.id.nav_daemon_clients) {
                reopenDaemonAfterClients = true
                runCatching { navController.navigateUp() }
                return
            }
            if ((stage.parent as? View)?.height == 0) {
                stage.post { animateDaemonScrollTo(open = true) }
            } else {
                animateDaemonScrollTo(open = true)
            }
            return
        }
        if (navController.currentDestination?.id == R.id.nav_daemon) return
        runCatching {
            navController.navigate(R.id.action_global_sanctum_daemon)
        }
    }

    fun isCurrentDestination(destinationId: Int): Boolean {
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        return navHostFragment?.navController?.currentDestination?.id == destinationId
    }

    override fun onDestinationChanged(
        controller: NavController, destination: NavDestination, arguments: Bundle?
    ) {
        val shouldImmersive = destination.id == R.id.nav_browser || destination.id == R.id.nav_site_settings
        if (shouldImmersive != isImmersiveBrowserMode) {
            setImmersiveBrowserMode(shouldImmersive)
        }
        val isDaemonHome = destination.id == R.id.nav_daemon
        val isDaemonFlow = isDaemonHome || destination.id == R.id.nav_daemon_clients
        if (daemonScrollPage != null) {
            if (destination.id == R.id.nav_daemon_clients) {
                daemonScrollAnimator?.cancel()
                setDaemonScrollOffsetImmediate(0f)
            } else if (reopenDaemonAfterClients) {
                reopenDaemonAfterClients = false
                setDaemonScrollOffsetImmediate(portraitStageHeight())
            }
        }
        if (!isImmersiveBrowserMode) {
            appbar.isVisible = !isDaemonHome
            bottomDockContainer?.isVisible = !isDaemonFlow
            navRailBar?.isVisible = !isDaemonFlow
            contentMainContainer?.let { container ->
                (container.layoutParams as? CoordinatorLayout.LayoutParams)?.let { lp ->
                    val targetBehavior = if (isDaemonHome) {
                        null
                    } else {
                        savedScrollingBehavior ?: AppBarLayout.ScrollingViewBehavior()
                    }
                    if (lp.behavior !== targetBehavior) {
                        lp.behavior = targetBehavior
                        container.layoutParams = lp
                    }
                }
                container.requestLayout()
                ViewCompat.requestApplyInsets(container)
            }
        }
        applyFullscreen()
        syncTabSelection(destination.id)
        val isTopLevel = destination.id == R.id.nav_home ||
            destination.id == R.id.nav_apps ||
            destination.id == R.id.nav_settings ||
            destination.id == R.id.nav_about
        frulinkHeaderBtnContainer?.isVisible = isTopLevel && !isImmersiveBrowserMode && !isDaemonFlow
        val isHome = destination.id == R.id.nav_home
        fab.tag = isHome
        fab.animate().cancel()
        if (isHome) {
            fab.show()
        } else {
            fab.hide()
            if (isDaemonFlow) {
                fab.isVisible = false
            }
        }
        dockBackdropView?.invalidateFromSource()
    }
}
