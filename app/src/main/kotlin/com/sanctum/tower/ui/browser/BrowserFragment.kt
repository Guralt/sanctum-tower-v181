package com.sanctum.tower.ui.browser

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.ui.GlassCard
import java.util.Locale

class BrowserFragment : MainFragment() {

    private data class PendingLocationPrompt(
        val origin: String,
        val displayHost: String,
        val callback: GeolocationPermissions.Callback
    )

    private data class PendingMediaPrompt(
        val request: PermissionRequest,
        val displayHost: String,
        val preApprovedResources: List<String>,
        val askResources: List<String>
    )

    private data class PendingOsLocationRequest(
        val origin: String,
        val callback: GeolocationPermissions.Callback
    )

    private data class PendingOsMediaRequest(
        val request: PermissionRequest,
        val targetResources: List<String>
    )

    private var retainedWebView: WebView? = null
    private var isStartScreen by mutableStateOf(true)
    private var currentUrl by mutableStateOf("")
    private var urlInput by mutableStateOf("")
    private var currentHost by mutableStateOf<String?>(null)
    private var failingUrl by mutableStateOf("")
    private var hasError by mutableStateOf(false)
    private var isLoading by mutableStateOf(false)
    private var loadProgress by mutableIntStateOf(0)
    private var canGoBack by mutableStateOf(false)
    private var canGoForward by mutableStateOf(false)

    private var pendingLocationPrompt by mutableStateOf<PendingLocationPrompt?>(null)
    private var pendingMediaPrompt by mutableStateOf<PendingMediaPrompt?>(null)
    private var pendingOsLocation: PendingOsLocationRequest? = null
    private var pendingOsMedia: PendingOsMediaRequest? = null

    private var lastAppliedHost: String? = null
    private var lastAppliedSnapshot: EffectiveSiteSettings? = null

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val ctx = context
        pendingOsLocation?.let { locReq ->
            pendingOsLocation = null
            val hasFine = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                (ctx != null && ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED)
            val hasCoarse = results[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
                (ctx != null && ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED)
            runCatching {
                locReq.callback.invoke(locReq.origin, hasFine || hasCoarse, false)
            }
        }
        pendingOsMedia?.let { mediaReq ->
            pendingOsMedia = null
            val grantedResources = mediaReq.targetResources.filter { res ->
                when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                        results[Manifest.permission.CAMERA] == true ||
                            (ctx != null && ContextCompat.checkSelfPermission(
                                ctx,
                                Manifest.permission.CAMERA
                            ) == PackageManager.PERMISSION_GRANTED)
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                        results[Manifest.permission.RECORD_AUDIO] == true ||
                            (ctx != null && ContextCompat.checkSelfPermission(
                                ctx,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED)
                    else -> false
                }
            }
            runCatching {
                if (grantedResources.isNotEmpty()) {
                    mediaReq.request.grant(grantedResources.toTypedArray())
                } else {
                    mediaReq.request.deny()
                }
            }
        }
    }

    private fun fulfillLocationAllow(origin: String, callback: GeolocationPermissions.Callback) {
        val ctx = context ?: run {
            runCatching { callback.invoke(origin, false, false) }
            return
        }
        val hasFine = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (hasFine || hasCoarse) {
            runCatching { callback.invoke(origin, true, false) }
        } else {
            pendingOsLocation = PendingOsLocationRequest(origin, callback)
            runtimePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    private fun fulfillMediaAllow(request: PermissionRequest, targetResources: List<String>) {
        val ctx = context ?: run {
            runCatching { request.deny() }
            return
        }
        if (targetResources.isEmpty()) {
            runCatching { request.deny() }
            return
        }
        val missingOsPermissions = mutableListOf<String>()
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in targetResources &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            missingOsPermissions.add(Manifest.permission.CAMERA)
        }
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in targetResources &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            missingOsPermissions.add(Manifest.permission.RECORD_AUDIO)
        }
        if (missingOsPermissions.isEmpty()) {
            runCatching { request.grant(targetResources.toTypedArray()) }
        } else {
            pendingOsMedia = PendingOsMediaRequest(request, targetResources)
            runtimePermissionLauncher.launch(missingOsPermissions.toTypedArray())
        }
    }

    private fun clearPendingPermissions() {
        pendingLocationPrompt?.let { prompt ->
            runCatching { prompt.callback.invoke(prompt.origin, false, false) }
        }
        pendingLocationPrompt = null
        pendingMediaPrompt?.let { prompt ->
            runCatching { prompt.request.deny() }
        }
        pendingMediaPrompt = null
        pendingOsLocation = null
        pendingOsMedia = null
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    BrowserScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.setImmersiveBrowserMode(true)
    }

    override fun onDestroy() {
        super.onDestroy()
        clearPendingPermissions()
        destroyRetainedWebView()
    }

    private fun destroyRetainedWebView() {
        BrowserSiteSettings.detachWebView(retainedWebView)
        retainedWebView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        }
        retainedWebView = null
        lastAppliedHost = null
        lastAppliedSnapshot = null
    }

    private fun resetToStartScreen() {
        clearPendingPermissions()
        hasError = false
        isLoading = false
        loadProgress = 0
        isStartScreen = true
        currentHost = null
        currentUrl = ""
        urlInput = ""
        canGoBack = false
        canGoForward = false
        retainedWebView?.let { wv ->
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.clearHistory()
        }
    }

    @Composable
    private fun BrowserScreen() {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val lifecycleOwner = viewLifecycleOwner
        val isDark = isSystemInDarkTheme()
        val keyboardController = LocalSoftwareKeyboardController.current

        var selectedEngine by remember { mutableStateOf(HailData.browserSearchEngine) }
        var showEngineDropdown by remember { mutableStateOf(false) }
        var effectiveDesktopMode by remember {
            mutableStateOf(BrowserSiteSettings.resolveForHost(currentHost).desktopMode)
        }
        var addressBarPosition by remember { mutableStateOf(HailData.browserAddressBarPosition) }
        var lastAppliedDark by remember { mutableStateOf<Boolean?>(null) }

        fun applySettingsForHost(
            webView: WebView?,
            host: String?,
            forceReload: Boolean = false,
            darkTheme: Boolean = isDark
        ) {
            if (webView == null) {
                effectiveDesktopMode = BrowserSiteSettings.resolveForHost(host).desktopMode
                return
            }
            val snapshot = BrowserSiteSettings.applyToWebView(webView, host, darkTheme)
            lastAppliedHost = BrowserSiteSettings.normalizeHost(host)
            lastAppliedSnapshot = snapshot
            effectiveDesktopMode = snapshot.desktopMode
            if (forceReload && !isStartScreen) {
                hasError = false
                webView.reload()
            }
        }

        fun configureWebViewCallbacks(webView: WebView) {
            webView.webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (isStartScreen) return
                    loadProgress = newProgress
                    isLoading = newProgress < 100
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    if (callback == null) return
                    if (isStartScreen) {
                        runCatching { callback.invoke(origin.orEmpty(), false, false) }
                        return
                    }
                    val targetOrigin = origin.orEmpty()
                    val host = BrowserSiteSettings.normalizeHost(targetOrigin) ?: currentHost
                    val effective = BrowserSiteSettings.resolveForHost(host)
                    when (effective.locationMode) {
                        HailData.PERM_BLOCK -> {
                            runCatching { callback.invoke(targetOrigin, false, false) }
                        }
                        HailData.PERM_ALLOW -> {
                            fulfillLocationAllow(targetOrigin, callback)
                        }
                        else -> {
                            val displayHost = host ?: targetOrigin.ifBlank { "This site" }
                            pendingLocationPrompt = PendingLocationPrompt(
                                origin = targetOrigin,
                                displayHost = displayHost,
                                callback = callback
                            )
                        }
                    }
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    val resources = request.resources?.toList().orEmpty()
                    val asksVideo = PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources
                    val asksAudio = PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources
                    if (isStartScreen || (!asksVideo && !asksAudio)) {
                        runCatching { request.deny() }
                        return
                    }
                    val originStr = request.origin?.toString()
                    val host = BrowserSiteSettings.normalizeHost(originStr) ?: currentHost
                    val effective = BrowserSiteSettings.resolveForHost(host)

                    val preApproved = mutableListOf<String>()
                    val toAsk = mutableListOf<String>()
                    if (asksVideo) {
                        when (effective.cameraMode) {
                            HailData.PERM_ALLOW -> preApproved.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                            HailData.PERM_ASK -> toAsk.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                        }
                    }
                    if (asksAudio) {
                        when (effective.microphoneMode) {
                            HailData.PERM_ALLOW -> preApproved.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                            HailData.PERM_ASK -> toAsk.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                        }
                    }

                    if (preApproved.isEmpty() && toAsk.isEmpty()) {
                        runCatching { request.deny() }
                        return
                    }
                    if (toAsk.isEmpty()) {
                        fulfillMediaAllow(request, preApproved)
                        return
                    }
                    val displayHost = host ?: originStr.orEmpty().ifBlank { "This site" }
                    pendingMediaPrompt = PendingMediaPrompt(
                        request = request,
                        displayHost = displayHost,
                        preApprovedResources = preApproved,
                        askResources = toAsk
                    )
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                    if (request == null) return
                    if (pendingMediaPrompt?.request === request) {
                        pendingMediaPrompt = null
                    }
                    if (pendingOsMedia?.request === request) {
                        pendingOsMedia = null
                    }
                }
            }
            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase(Locale.ROOT)
                    if (scheme == "http" || scheme == "https") {
                        if (request.isForMainFrame && view != null) {
                            val targetHost = BrowserSiteSettings.normalizeHost(uri.toString())
                            if (targetHost != null && targetHost != lastAppliedHost) {
                                applySettingsForHost(view, targetHost, forceReload = false)
                            }
                        }
                        return false
                    }
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }

                override fun onPageStarted(
                    view: WebView?,
                    url: String?,
                    favicon: Bitmap?
                ) {
                    if (url.isNullOrBlank() || url == "about:blank") return
                    isLoading = true
                    hasError = false
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                    urlInput = url
                    currentUrl = url
                    val newHost = BrowserSiteSettings.normalizeHost(url)
                    currentHost = newHost
                    if (view != null && newHost != lastAppliedHost) {
                        applySettingsForHost(view, newHost, forceReload = false)
                    }
                }

                override fun doUpdateVisitedHistory(
                    view: WebView?,
                    url: String?,
                    isReload: Boolean
                ) {
                    if (isStartScreen || url.isNullOrBlank() || url == "about:blank") return
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                    urlInput = url
                    currentUrl = url
                    val newHost = BrowserSiteSettings.normalizeHost(url)
                    currentHost = newHost
                    if (view != null && newHost != lastAppliedHost) {
                        applySettingsForHost(view, newHost, forceReload = false)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (isStartScreen || url == "about:blank") return
                    isLoading = false
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true && !isStartScreen) {
                        hasError = true
                        isLoading = false
                        failingUrl = request.url?.toString() ?: currentUrl
                    }
                }
            }
            webView.setDownloadListener { url, _, _, _, _ ->
                if (!url.isNullOrBlank()) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }
            }
        }

        fun exitBrowser() {
            clearPendingPermissions()
            destroyRetainedWebView()
            (activity as? MainActivity)?.setImmersiveBrowserMode(false)
            findNavController().navigateUp()
        }

        fun loadResolved(input: String) {
            val resolved = resolveBrowserInput(input, selectedEngine)
            if (resolved.isBlank()) return
            keyboardController?.hide()
            val targetHost = BrowserSiteSettings.normalizeHost(resolved)
            hasError = false
            isStartScreen = false
            currentUrl = resolved
            urlInput = resolved
            currentHost = targetHost
            isLoading = true
            loadProgress = 10
            applySettingsForHost(retainedWebView, targetHost, forceReload = false)
            retainedWebView?.loadUrl(resolved)
        }

        val backCallback = remember {
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val wv = retainedWebView
                    if (hasError) {
                        hasError = false
                        if (wv != null && wv.canGoBack()) {
                            wv.goBack()
                        } else {
                            resetToStartScreen()
                        }
                    } else if (!isStartScreen && wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else if (!isStartScreen) {
                        resetToStartScreen()
                    } else {
                        isEnabled = false
                        clearPendingPermissions()
                        destroyRetainedWebView()
                        (activity as? MainActivity)?.setImmersiveBrowserMode(false)
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        }

        DisposableEffect(lifecycleOwner) {
            (activity as? MainActivity)?.setImmersiveBrowserMode(true)
            requireActivity().onBackPressedDispatcher.addCallback(lifecycleOwner, backCallback)
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        (activity as? MainActivity)?.setImmersiveBrowserMode(true)
                        retainedWebView?.onResume()
                        selectedEngine = HailData.browserSearchEngine
                        addressBarPosition = HailData.browserAddressBarPosition

                        val host = if (isStartScreen) null else currentHost
                        val prevHost = lastAppliedHost
                        val prevSnap = lastAppliedSnapshot
                        val needsReload = !isStartScreen &&
                            BrowserSiteSettings.shouldReloadOnReturn(prevHost, prevSnap, host)
                        applySettingsForHost(retainedWebView, host, forceReload = needsReload)
                    }
                    Lifecycle.Event.ON_PAUSE -> {
                        retainedWebView?.onPause()
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                backCallback.remove()
                lifecycleOwner.lifecycle.removeObserver(observer)
                (retainedWebView?.parent as? ViewGroup)?.removeView(retainedWebView)
            }
        }

        @Composable
        fun BrowserToolbar(isBottom: Boolean) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = colors.glassPanel,
                tonalElevation = 2.dp
            ) {
                Column(
                    modifier = if (isBottom) {
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
                            )
                            .navigationBarsPadding()
                            .imePadding()
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.statusBars
                                    .union(WindowInsets.displayCutout)
                                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                            )
                    }
                ) {
                    if (isBottom && isLoading && !hasError && !isStartScreen) {
                        LinearProgressIndicator(
                            progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp),
                            color = colors.accent,
                            trackColor = colors.glassPanel
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Close / Exit Action
                        IconButton(
                            onClick = { exitBrowser() },
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.browser_close),
                                tint = colors.accent
                            )
                        }

                        // Back in WebView history
                        IconButton(
                            onClick = {
                                val wv = retainedWebView
                                if (wv != null && wv.canGoBack()) {
                                    hasError = false
                                    wv.goBack()
                                } else if (!isStartScreen) {
                                    resetToStartScreen()
                                }
                            },
                            enabled = !isStartScreen,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "Back",
                                tint = if (!isStartScreen && canGoBack) {
                                    colors.accent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                }
                            )
                        }

                        // Forward in WebView history
                        IconButton(
                            onClick = {
                                val wv = retainedWebView
                                if (wv != null && wv.canGoForward()) {
                                    hasError = false
                                    wv.goForward()
                                }
                            },
                            enabled = !isStartScreen && canGoForward,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = "Forward",
                                tint = if (!isStartScreen && canGoForward) {
                                    colors.accent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                }
                            )
                        }

                        // Address Bar / Query Field
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(colors.glassPanelElevated)
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isStartScreen) {
                                        Icons.Outlined.Search
                                    } else {
                                        Icons.Outlined.Language
                                    },
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))

                                BasicTextField(
                                    value = urlInput,
                                    onValueChange = { urlInput = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontSize = 13.sp
                                    ),
                                    cursorBrush = SolidColor(colors.accent),
                                    keyboardOptions = KeyboardOptions(
                                        imeAction = ImeAction.Go,
                                        keyboardType = KeyboardType.Uri
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onGo = { loadResolved(urlInput) },
                                        onSearch = { loadResolved(urlInput) }
                                    ),
                                    decorationBox = { innerTextField ->
                                        if (urlInput.isEmpty()) {
                                            Text(
                                                text = stringResource(R.string.browser_search_or_url),
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                    fontSize = 13.sp
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        innerTextField()
                                    }
                                )

                                if (urlInput.isNotEmpty()) {
                                    IconButton(
                                        onClick = { urlInput = "" },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Clear,
                                            contentDescription = "Clear",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }

                                if (!isStartScreen) {
                                    IconButton(
                                        onClick = {
                                            hasError = false
                                            if (isLoading) {
                                                retainedWebView?.stopLoading()
                                                isLoading = false
                                            } else {
                                                retainedWebView?.reload()
                                            }
                                        },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isLoading) {
                                                Icons.Outlined.Close
                                            } else {
                                                Icons.Outlined.Refresh
                                            },
                                            contentDescription = "Reload",
                                            tint = colors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Desktop / Mobile UA Toggle
                        IconButton(
                            onClick = {
                                val activeHost = if (isStartScreen) null else currentHost
                                effectiveDesktopMode = BrowserSiteSettings.toggleDesktopModeForHost(activeHost)
                                applySettingsForHost(
                                    webView = retainedWebView,
                                    host = activeHost,
                                    forceReload = !isStartScreen
                                )
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = if (effectiveDesktopMode) {
                                    Icons.Outlined.DesktopWindows
                                } else {
                                    Icons.Outlined.Smartphone
                                },
                                contentDescription = stringResource(R.string.browser_desktop_site),
                                tint = if (effectiveDesktopMode) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Search Engine Selection Dropdown
                        Box {
                            IconButton(
                                onClick = { showEngineDropdown = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Public,
                                    contentDescription = stringResource(R.string.browser_search_engine),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DropdownMenu(
                                expanded = showEngineDropdown,
                                onDismissRequest = { showEngineDropdown = false },
                                modifier = Modifier.background(colors.glassPanelElevated)
                            ) {
                                listOf(
                                    HailData.SEARCH_ENGINE_DUCKDUCKGO to "DuckDuckGo",
                                    HailData.SEARCH_ENGINE_GOOGLE to "Google",
                                    HailData.SEARCH_ENGINE_BING to "Bing",
                                    HailData.SEARCH_ENGINE_BRAVE to "Brave"
                                ).forEach { (engineKey, engineName) ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = engineName,
                                                    color = if (selectedEngine == engineKey) {
                                                        colors.accent
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurface
                                                    }
                                                )
                                                if (selectedEngine == engineKey) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Check,
                                                        contentDescription = null,
                                                        tint = colors.accent,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        },
                                        onClick = {
                                            selectedEngine = engineKey
                                            HailData.browserSearchEngine = engineKey
                                            showEngineDropdown = false
                                        }
                                    )
                                }
                            }
                        }

                        // Gear Icon -> Opens Site Settings (for current host, or Start screen globals)
                        IconButton(
                            onClick = {
                                val hostArg = if (isStartScreen) null else currentHost
                                lastAppliedHost = BrowserSiteSettings.normalizeHost(hostArg)
                                lastAppliedSnapshot = BrowserSiteSettings.resolveForHost(hostArg)
                                runCatching {
                                    findNavController().navigate(
                                        R.id.nav_site_settings,
                                        bundleOf(SiteSettingsFragment.ARG_SITE_HOST to hostArg)
                                    )
                                }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(R.string.browser_site_settings_title),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (!isBottom && isLoading && !hasError && !isStartScreen) {
                        LinearProgressIndicator(
                            progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp),
                            color = colors.accent,
                            trackColor = colors.glassPanel
                        )
                    }
                }
            }
        }

        val browserViewport = remember {
            movableContentOf { containerModifier: Modifier ->
                @Suppress("NAME_SHADOWING")
                val colors = SanctumTheme.colors
                @Suppress("NAME_SHADOWING")
                val isDark = isSystemInDarkTheme()
                Box(
                    modifier = containerModifier.fillMaxWidth()
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val existing = retainedWebView
                            val wv = if (existing != null) {
                                (existing.parent as? ViewGroup)?.removeView(existing)
                                existing
                            } else {
                                WebView(ctx).also { retainedWebView = it }
                            }
                            wv.setBackgroundColor(colors.background.toArgb())
                            configureWebViewCallbacks(wv)
                            BrowserSiteSettings.attachWebView(wv)
                            val activeHost = if (isStartScreen) null else currentHost
                            applySettingsForHost(wv, activeHost, forceReload = false, darkTheme = isDark)
                            lastAppliedDark = isDark
                            wv
                        },
                        update = { view ->
                            if (lastAppliedDark != isDark) {
                                lastAppliedDark = isDark
                                view.setBackgroundColor(colors.background.toArgb())
                                val activeHost = if (isStartScreen) null else currentHost
                                val prevSnap = lastAppliedSnapshot
                                applySettingsForHost(view, activeHost, forceReload = false, darkTheme = isDark)
                                if (!hasError && !isStartScreen && prevSnap != lastAppliedSnapshot) {
                                    view.reload()
                                }
                            }
                        }
                    )

                    // Built-in Compose Start Screen (zero network requests on open)
                    if (isStartScreen && !hasError) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.background)
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Public,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(40.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = stringResource(R.string.browser_title),
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = stringResource(R.string.browser_start_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(28.dp))

                                // Search Engine Picker Chips
                                Text(
                                    text = stringResource(R.string.browser_search_engine),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    listOf(
                                        HailData.SEARCH_ENGINE_DUCKDUCKGO to "DuckDuckGo",
                                        HailData.SEARCH_ENGINE_GOOGLE to "Google",
                                        HailData.SEARCH_ENGINE_BING to "Bing",
                                        HailData.SEARCH_ENGINE_BRAVE to "Brave"
                                    ).forEach { (key, label) ->
                                        val selected = selectedEngine == key
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                selectedEngine = key
                                                HailData.browserSearchEngine = key
                                            },
                                            label = { Text(text = label, fontSize = 12.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = colors.accent,
                                                selectedLabelColor = colors.onAccent
                                            )
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(24.dp))

                                // Quick Shortcuts Cards
                                Text(
                                    text = "Quick Links",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    listOf(
                                        "DuckDuckGo" to "https://duckduckgo.com",
                                        "Wikipedia" to "https://wikipedia.org"
                                    ).forEach { (name, target) ->
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { loadResolved(target) },
                                            shape = RoundedCornerShape(12.dp),
                                            color = colors.glassPanel,
                                            border = BorderStroke(1.dp, colors.glassBorder)
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(12.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Language,
                                                    contentDescription = null,
                                                    tint = colors.accent,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Text(
                                                    text = name,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Error State: reusing Router GlassCard pattern
                    if (hasError) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.background)
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            GlassCard {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.WifiOff,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(36.dp)
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = stringResource(R.string.browser_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = stringResource(
                                            R.string.browser_error_unreachable,
                                            failingUrl
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Button(
                                            onClick = {
                                                hasError = false
                                                isLoading = true
                                                loadProgress = 10
                                                retainedWebView?.reload()
                                            },
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = colors.accent,
                                                contentColor = colors.onAccent
                                            )
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = stringResource(R.string.router_retry),
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                hasError = false
                                                val wv = retainedWebView
                                                if (wv != null && wv.canGoBack()) {
                                                    wv.goBack()
                                                } else {
                                                    resetToStartScreen()
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                            border = BorderStroke(1.dp, colors.glassBorder)
                                        ) {
                                            Text(
                                                text = stringResource(android.R.string.cancel),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TextButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(
                                                        Intent.ACTION_VIEW,
                                                        Uri.parse(failingUrl)
                                                    )
                                                )
                                            }
                                        }
                                    ) {
                                        Text(
                                            text = stringResource(R.string.router_open_external),
                                            color = colors.accent,
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val isBottomToolbar = addressBarPosition == HailData.ADDRESS_BAR_BOTTOM
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
        ) {
            if (isBottomToolbar) {
                browserViewport(Modifier.weight(1f))
                BrowserToolbar(isBottom = true)
            } else {
                BrowserToolbar(isBottom = false)
                browserViewport(Modifier.weight(1f))
            }
        }

        // In-app Location Permission Dialog (when site/global mode is Ask)
        pendingLocationPrompt?.let { prompt ->
            AlertDialog(
                containerColor = colors.glassDialog,
                tonalElevation = 0.dp,
                modifier = Modifier.border(
                    BorderStroke(1.dp, colors.glassBorderStrong),
                    RoundedCornerShape(24.dp)
                ),
                onDismissRequest = {
                    pendingLocationPrompt = null
                    runCatching { prompt.callback.invoke(prompt.origin, false, false) }
                },
                title = {
                    Text(
                        text = stringResource(R.string.browser_perm_location_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.browser_perm_location_msg, prompt.displayHost),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingLocationPrompt = null
                            fulfillLocationAllow(prompt.origin, prompt.callback)
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.browser_perm_allow),
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            pendingLocationPrompt = null
                            runCatching { prompt.callback.invoke(prompt.origin, false, false) }
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.browser_perm_block),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }

        // In-app Camera / Microphone Permission Dialog (when site/global mode is Ask)
        pendingMediaPrompt?.let { prompt ->
            val asksVideo = PermissionRequest.RESOURCE_VIDEO_CAPTURE in prompt.askResources
            val asksAudio = PermissionRequest.RESOURCE_AUDIO_CAPTURE in prompt.askResources
            val resourceLabel = when {
                asksVideo && asksAudio -> stringResource(R.string.browser_perm_camera_and_mic_label)
                asksVideo -> stringResource(R.string.browser_perm_camera_label)
                else -> stringResource(R.string.browser_perm_mic_label)
            }
            AlertDialog(
                containerColor = colors.glassDialog,
                tonalElevation = 0.dp,
                modifier = Modifier.border(
                    BorderStroke(1.dp, colors.glassBorderStrong),
                    RoundedCornerShape(24.dp)
                ),
                onDismissRequest = {
                    pendingMediaPrompt = null
                    if (prompt.preApprovedResources.isNotEmpty()) {
                        fulfillMediaAllow(prompt.request, prompt.preApprovedResources)
                    } else {
                        runCatching { prompt.request.deny() }
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.browser_perm_media_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.browser_perm_media_msg,
                            prompt.displayHost,
                            resourceLabel
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingMediaPrompt = null
                            fulfillMediaAllow(
                                prompt.request,
                                prompt.preApprovedResources + prompt.askResources
                            )
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.browser_perm_allow),
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            pendingMediaPrompt = null
                            if (prompt.preApprovedResources.isNotEmpty()) {
                                fulfillMediaAllow(prompt.request, prompt.preApprovedResources)
                            } else {
                                runCatching { prompt.request.deny() }
                            }
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.browser_perm_block),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    }

    companion object {
        /**
         * Resolves address bar input according to Phase 1 rules:
         * 1. Text with a scheme loads as-is
         * 2. A host or IP containing a dot is treated as a URL:
         *    - https by default
         *    - http for private/LAN IPs
         * 3. Anything else is a search using the selected search engine
         */
        fun resolveBrowserInput(input: String, searchEngine: String): String {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return ""

            // 1. Text with a scheme loads as-is
            if (trimmed.contains("://")) {
                return trimmed
            }

            // 2. A host or IP containing a dot is treated as a URL (unless it has spaces, indicating a search)
            if (!trimmed.contains(' ') && trimmed.contains('.')) {
                val hostPart = trimmed.substringBefore('/').substringBefore(':').substringBefore('?')
                return if (isPrivateOrLanIp(hostPart)) {
                    "http://$trimmed"
                } else {
                    "https://$trimmed"
                }
            }

            // 3. Anything else is a search
            return HailData.getSearchUrl(trimmed, searchEngine)
        }

        /**
         * Checks if a host is an IPv4 private or local area network address (RFC 1918, loopback, link-local).
         */
        fun isPrivateOrLanIp(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false

            val (p0, p1, _, _) = octets
            // 10.0.0.0 - 10.255.255.255
            if (p0 == 10) return true
            // 172.16.0.0 - 172.31.255.255
            if (p0 == 172 && p1 in 16..31) return true
            // 192.168.0.0 - 192.168.255.255
            if (p0 == 192 && p1 == 168) return true
            // 127.0.0.0 - 127.255.255.255 (Loopback)
            if (p0 == 127) return true
            // 169.254.0.0 - 169.254.255.255 (Link-local)
            if (p0 == 169 && p1 == 254) return true

            return false
        }
    }
}
