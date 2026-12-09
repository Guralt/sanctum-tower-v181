package com.sanctum.tower.ui.main

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.view.Menu
import android.view.View
import android.view.ViewGroup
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
import com.sanctum.tower.services.VeritasQSTileService
import com.sanctum.tower.ui.terminal.TerminalActivity
import com.sanctum.tower.utils.HPolicy
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import com.sanctum.tower.views.BackdropCoordinatorLayout
import com.sanctum.tower.views.BottomDockBackdropView
import com.sanctum.tower.vpn.service.SanctumVpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainActivity : AppCompatActivity(), NavController.OnDestinationChangedListener {
    lateinit var fab: ExtendedFloatingActionButton
    lateinit var appbar: AppBarLayout
    private var lastNavTapTime = 0L
    private var dockBackdropView: BottomDockBackdropView? = null
    private var bottomNavBar: NavigationBarView? = null
    private var navRailBar: NavigationBarView? = null
    private var bottomDockContainer: View? = null
    private var contentMainContainer: View? = null
    private var savedScrollingBehavior: CoordinatorLayout.Behavior<*>? = null
    private var lastSelectedTabId: Int = R.id.nav_home
    private var pendingOpenMirage: Boolean = false
    private var pendingOpenDaemon: Boolean = false
    private var pendingOpenDimmer: Boolean = false

    companion object {
        const val EXTRA_OPEN_DAEMON = "com.sanctum.tower.EXTRA_OPEN_DAEMON"
        const val EXTRA_OPEN_DIMMER = "com.sanctum.tower.EXTRA_OPEN_DIMMER"
    }

    var isImmersiveBrowserMode: Boolean = false
        private set

    private val _bottomDockClearance = MutableStateFlow(0)
    val bottomDockClearance: StateFlow<Int> = _bottomDockClearance.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (handleQsTilePreferencesIntent(intent, finishAfterRoute = true)) return
        WindowCompat.setDecorFitsSystemWindows(window, false)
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
    }

    private fun navigateToMirageIfPending() {
        if ((!pendingOpenMirage && !pendingOpenDaemon && !pendingOpenDimmer) || supportFragmentManager.isStateSaved) return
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
        (bottomDockContainer as? com.sanctum.tower.views.FloatingGlassDockLayout)?.onCenterPullUp = {
            openSanctumDaemonScreen()
        }
        daemonPullHandle?.setOnClickListener {
            openSanctumDaemonScreen()
        }
        navRail?.headerView?.findViewById<View>(R.id.nav_rail_daemon_trigger)?.setOnClickListener {
            openSanctumDaemonScreen()
        }
        bottomDockContainer?.let { dock ->
            dock.applyDefaultInsetter { marginRelative(isRtl, start = true, end = true, bottom = true) }
            val rootGroup = root as ViewGroup
            val sourceLayout = appBarMain.root as? BackdropCoordinatorLayout
            if (sourceLayout != null) {
                bottomDockBackdrop?.bindBackdropTarget(rootGroup, dock, sourceLayout)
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
        R.id.nav_neural_transfer -> R.id.nav_settings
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

    fun openSanctumDaemonScreen() {
        if (supportFragmentManager.isStateSaved) return
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        val navController = navHostFragment?.navController ?: return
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
