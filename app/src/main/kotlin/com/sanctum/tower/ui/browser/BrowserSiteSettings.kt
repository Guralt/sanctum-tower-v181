package com.sanctum.tower.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.web.applyThemeDarkening
import java.lang.ref.WeakReference
import java.util.Locale

data class EffectiveSiteSettings(
    val javascriptEnabled: Boolean,
    val loadImages: Boolean,
    val cookieMode: String,
    val domStorageEnabled: Boolean,
    val darkenPages: String,
    val textZoom: Int,
    val desktopMode: Boolean,
    val locationMode: String,
    val cameraMode: String,
    val microphoneMode: String,
    val popupsEnabled: Boolean,
    val autoplayEnabled: Boolean
)

object BrowserSiteSettings {

    private const val DESKTOP_CHROME_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private var activeWebViewRef: WeakReference<WebView>? = null

    fun attachWebView(webView: WebView) {
        activeWebViewRef = WeakReference(webView)
    }

    fun detachWebView(webView: WebView?) {
        if (webView == null || activeWebViewRef?.get() === webView) {
            activeWebViewRef = null
        }
    }

    fun normalizeHost(urlOrHost: String?): String? {
        val trimmed = urlOrHost?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = if (trimmed.contains("://")) {
            val parsed = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") return null
            parsed
        } else {
            val lower = trimmed.lowercase(Locale.ROOT)
            if (trimmed.contains(' ') ||
                lower.startsWith("about:") ||
                lower.startsWith("data:") ||
                lower.startsWith("javascript:") ||
                lower.startsWith("blob:") ||
                lower.startsWith("file:")
            ) {
                return null
            }
            runCatching { Uri.parse("https://$trimmed") }.getOrNull() ?: return null
        }
        val host = uri.host?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
        return host?.takeIf { it.isNotEmpty() }
    }

    fun normalizeCookieMode(raw: String?): String = when (raw) {
        HailData.COOKIE_MODE_BLOCK_ALL -> HailData.COOKIE_MODE_BLOCK_ALL
        HailData.COOKIE_MODE_BLOCK_THIRD_PARTY,
        "accept_first_party",
        "isolate_third_party",
        "accept_non_trackers",
        "accept_visited" -> HailData.COOKIE_MODE_BLOCK_THIRD_PARTY
        else -> HailData.COOKIE_MODE_ACCEPT_ALL
    }

    fun normalizePermissionMode(raw: String?): String =
        raw?.takeIf { it in HailData.BROWSER_PERMISSION_MODES } ?: HailData.PERM_ASK

    fun resolveGlobal(): EffectiveSiteSettings = EffectiveSiteSettings(
        javascriptEnabled = HailData.browserJavascriptEnabled,
        loadImages = HailData.browserLoadImages,
        cookieMode = normalizeCookieMode(HailData.browserCookieMode),
        domStorageEnabled = HailData.browserDomStorage,
        darkenPages = HailData.browserDarkenPages,
        textZoom = HailData.browserTextZoom,
        desktopMode = HailData.browserDesktopMode,
        locationMode = normalizePermissionMode(HailData.browserLocationMode),
        cameraMode = normalizePermissionMode(HailData.browserCameraMode),
        microphoneMode = normalizePermissionMode(HailData.browserMicrophoneMode),
        popupsEnabled = HailData.browserPopupsEnabled,
        autoplayEnabled = HailData.browserAutoplayEnabled
    )

    fun resolveForHost(host: String?): EffectiveSiteSettings {
        val normalized = normalizeHost(host) ?: return resolveGlobal()
        return EffectiveSiteSettings(
            javascriptEnabled = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_JAVASCRIPT)
                ?: HailData.browserJavascriptEnabled,
            loadImages = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_LOAD_IMAGES)
                ?: HailData.browserLoadImages,
            cookieMode = HailData.getSiteStringOverride(normalized, HailData.SITE_SETTING_COOKIE_MODE)
                ?.let { normalizeCookieMode(it) }
                ?: normalizeCookieMode(HailData.browserCookieMode),
            domStorageEnabled = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_DOM_STORAGE)
                ?: HailData.browserDomStorage,
            darkenPages = HailData.getSiteStringOverride(normalized, HailData.SITE_SETTING_DARKEN_PAGES)
                ?.takeIf { it in HailData.BROWSER_DARKEN_MODES }
                ?: HailData.browserDarkenPages,
            textZoom = (HailData.getSiteIntOverride(normalized, HailData.SITE_SETTING_TEXT_ZOOM)
                ?: HailData.browserTextZoom).coerceIn(50, 200),
            desktopMode = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_DESKTOP_MODE)
                ?: HailData.browserDesktopMode,
            locationMode = HailData.getSiteStringOverride(normalized, HailData.SITE_SETTING_LOCATION)
                ?.takeIf { it in HailData.BROWSER_PERMISSION_MODES }
                ?: normalizePermissionMode(HailData.browserLocationMode),
            cameraMode = HailData.getSiteStringOverride(normalized, HailData.SITE_SETTING_CAMERA)
                ?.takeIf { it in HailData.BROWSER_PERMISSION_MODES }
                ?: normalizePermissionMode(HailData.browserCameraMode),
            microphoneMode = HailData.getSiteStringOverride(normalized, HailData.SITE_SETTING_MICROPHONE)
                ?.takeIf { it in HailData.BROWSER_PERMISSION_MODES }
                ?: normalizePermissionMode(HailData.browserMicrophoneMode),
            popupsEnabled = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_POPUPS)
                ?: HailData.browserPopupsEnabled,
            autoplayEnabled = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_AUTOPLAY)
                ?: HailData.browserAutoplayEnabled
        )
    }

    fun hasDesktopOverride(host: String?): Boolean {
        val normalized = normalizeHost(host) ?: return false
        return HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_DESKTOP_MODE) != null
    }

    fun toggleDesktopModeForHost(host: String?): Boolean {
        val normalized = normalizeHost(host)
        if (normalized != null && hasDesktopOverride(normalized)) {
            val current = HailData.getSiteBooleanOverride(normalized, HailData.SITE_SETTING_DESKTOP_MODE)
                ?: HailData.browserDesktopMode
            val next = !current
            HailData.setSiteBooleanOverride(normalized, HailData.SITE_SETTING_DESKTOP_MODE, next)
            return next
        }
        val next = !HailData.browserDesktopMode
        HailData.browserDesktopMode = next
        return next
    }

    fun shouldReloadOnReturn(
        previousHost: String?,
        previousSnapshot: EffectiveSiteSettings?,
        currentHost: String?
    ): Boolean {
        val normalizedCurrent = normalizeHost(currentHost) ?: return false
        if (previousSnapshot == null) return false
        if (normalizeHost(previousHost) != normalizedCurrent) return true
        return previousSnapshot != resolveForHost(normalizedCurrent)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun applyToWebView(
        webView: WebView,
        host: String?,
        isAppDark: Boolean
    ): EffectiveSiteSettings {
        val normalizedHost = normalizeHost(host)
        val effective = resolveForHost(normalizedHost)

        webView.settings.apply {
            javaScriptEnabled = effective.javascriptEnabled
            loadsImagesAutomatically = effective.loadImages
            blockNetworkImage = !effective.loadImages
            domStorageEnabled = effective.domStorageEnabled
            textZoom = effective.textZoom.coerceIn(50, 200)
            userAgentString = if (effective.desktopMode) DESKTOP_CHROME_USER_AGENT else null
            setGeolocationEnabled(effective.locationMode != HailData.PERM_BLOCK)
            javaScriptCanOpenWindowsAutomatically = effective.popupsEnabled
            mediaPlaybackRequiresUserGesture = !effective.autoplayEnabled
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        val shouldDarken = when (effective.darkenPages) {
            HailData.DARKEN_ALWAYS_DARK -> true
            HailData.DARKEN_OFF -> false
            else -> isAppDark
        }
        applyThemeDarkening(webView, shouldDarken)

        // Per-navigation flip of Android WebView's single process-wide CookieManager switch
        // (not true per-site isolation). Previously stored cookies remain stored unless Clear cookies is tapped.
        val cookieManager = CookieManager.getInstance()
        when (effective.cookieMode) {
            HailData.COOKIE_MODE_BLOCK_ALL -> {
                cookieManager.setAcceptCookie(false)
                cookieManager.setAcceptThirdPartyCookies(webView, false)
            }
            HailData.COOKIE_MODE_BLOCK_THIRD_PARTY -> {
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(webView, false)
            }
            else -> {
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(webView, true)
            }
        }

        return effective
    }

    fun clearCookies(onComplete: () -> Unit = {}) {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies {
                runCatching { cookieManager.flush() }
                onComplete()
            }
        }.onFailure { onComplete() }
    }

    fun clearCache(context: Context, onComplete: () -> Unit = {}) {
        runCatching {
            val active = activeWebViewRef?.get()
            if (active != null) {
                active.clearCache(true)
            } else {
                WebView(context).apply {
                    clearCache(true)
                    destroy()
                }
            }
        }
        onComplete()
    }
}
