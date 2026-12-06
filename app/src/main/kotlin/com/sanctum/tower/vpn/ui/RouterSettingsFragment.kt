package com.sanctum.tower.vpn.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.sanctum.tower.ui.web.applyThemeDarkening
import com.sanctum.tower.R
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import java.net.Inet4Address
import java.util.Locale

class RouterSettingsFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    RouterSettingsScreen()
                }
            }
        }
    }


    private fun findWifiInternetNetwork(cm: ConnectivityManager?): Network? {
        if (cm == null) return null
        @Suppress("DEPRECATION")
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return null
        for (net in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                return net
            }
        }
        return null
    }

    private fun isValidIpv4Gateway(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        if (ip == "127.0.0.1" || ip == "0.0.0.0") return false
        val parts = ip.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val num = part.toIntOrNull()
            num != null && num in 0..255
        }
    }

    private fun resolveRouterGateway(context: Context): String {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiNet = findWifiInternetNetwork(cm)
        if (cm != null && wifiNet != null) {
            val lp = runCatching { cm.getLinkProperties(wifiNet) }.getOrNull()
            if (lp != null) {
                for (route in lp.routes) {
                    val hasGw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        route.hasGateway()
                    } else {
                        route.gateway != null
                    }
                    if (route.isDefaultRoute || hasGw) {
                        val gw = route.gateway
                        if (gw is Inet4Address) {
                            val host = gw.hostAddress
                            if (isValidIpv4Gateway(host)) {
                                return host
                            }
                        }
                    }
                }
            }
        }

        // Fallback detection (only if LinkProperties yields nothing): WifiManager.dhcpInfo.gateway
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val dhcp = runCatching { wm?.dhcpInfo }.getOrNull()
        if (dhcp != null && dhcp.gateway != 0) {
            val gwInt = dhcp.gateway
            val ip = "${gwInt and 0xFF}.${(gwInt shr 8) and 0xFF}.${(gwInt shr 16) and 0xFF}.${(gwInt shr 24) and 0xFF}"
            if (isValidIpv4Gateway(ip)) {
                return ip
            }
        }

        return FALLBACK_GATEWAY
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun RouterSettingsScreen() {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val bottomDockPadding = rememberBottomDockPaddingDp()
        val lifecycleOwner = viewLifecycleOwner
        val isDark = isSystemInDarkTheme()

        var currentGateway by remember { mutableStateOf(resolveRouterGateway(context)) }
        var currentUrl by remember { mutableStateOf("http://$currentGateway/") }
        var lastAppliedDark by remember { mutableStateOf<Boolean?>(null) }

        var webViewRef by remember { mutableStateOf<WebView?>(null) }
        var isLoading by remember { mutableStateOf(true) }
        var loadProgress by remember { mutableIntStateOf(0) }
        var hasError by remember { mutableStateOf(false) }

        val backCallback = remember {
            object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    val webView = webViewRef
                    if (webView != null && webView.canGoBack() && !hasError) {
                        webView.goBack()
                    } else {
                        isEnabled = false
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        }

        DisposableEffect(lifecycleOwner) {
            requireActivity().onBackPressedDispatcher.addCallback(lifecycleOwner, backCallback)
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> webViewRef?.onResume()
                    Lifecycle.Event.ON_PAUSE -> webViewRef?.onPause()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                backCallback.remove()
                lifecycleOwner.lifecycle.removeObserver(observer)
                webViewRef?.let { webView ->
                    webView.stopLoading()
                    webView.destroy()
                }
                webViewRef = null
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .padding(bottom = bottomDockPadding)
        ) {
            if (isLoading && !hasError) {
                LinearProgressIndicator(
                    progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = colors.accent,
                    trackColor = colors.glassPanel
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(colors.background.toArgb())
                            applyThemeDarkening(this, isDark)
                            lastAppliedDark = isDark
                            CookieManager.getInstance().setAcceptCookie(true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                userAgentString = DESKTOP_CHROME_USER_AGENT
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                builtInZoomControls = true
                                displayZoomControls = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                    isLoading = newProgress < 100
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase(Locale.ROOT)
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: Bitmap?
                                ) {
                                    isLoading = true
                                    hasError = false
                                    backCallback.isEnabled = view?.canGoBack() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    backCallback.isEnabled = view?.canGoBack() == true && !hasError
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        hasError = true
                                        isLoading = false
                                        backCallback.isEnabled = false
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?
                                ) {
                                    if (request?.isForMainFrame == true &&
                                        errorResponse != null &&
                                        errorResponse.statusCode >= 400
                                    ) {
                                        hasError = true
                                        isLoading = false
                                        backCallback.isEnabled = false
                                    }
                                }
                            }
                            webViewRef = this
                            loadUrl(currentUrl)
                        }
                    },
                    update = { view ->
                        backCallback.isEnabled = view.canGoBack() && !hasError
                        if (lastAppliedDark != isDark) {
                            lastAppliedDark = isDark
                            view.setBackgroundColor(colors.background.toArgb())
                            applyThemeDarkening(view, isDark)
                            if (!hasError) {
                                view.reload()
                            }
                        }
                    }
                )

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
                                    text = stringResource(R.string.router_settings_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = stringResource(R.string.router_unreachable, currentGateway),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                            val newGateway = resolveRouterGateway(context)
                                            currentGateway = newGateway
                                            val newUrl = "http://$newGateway/"
                                            currentUrl = newUrl
                                            webViewRef?.loadUrl(newUrl)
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
                                            isLoading = true
                                            loadProgress = 10
                                            webViewRef?.reload()
                                        },
                                        modifier = Modifier.weight(1f),
                                        border = BorderStroke(1.dp, colors.glassBorder)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.router_reload),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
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

    companion object {
        private const val FALLBACK_GATEWAY = "192.168.8.1"
        private const val DESKTOP_CHROME_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}
