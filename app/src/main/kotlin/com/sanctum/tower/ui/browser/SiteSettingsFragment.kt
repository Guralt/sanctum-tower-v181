package com.sanctum.tower.ui.browser

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.HUI
import com.sanctum.tower.vpn.ui.GlassCard
import kotlin.math.roundToInt

private enum class SiteChoiceTarget {
    SITE_LOCATION,
    SITE_CAMERA,
    SITE_MICROPHONE,
    SITE_JAVASCRIPT,
    SITE_LOAD_IMAGES,
    SITE_COOKIE,
    SITE_DOM_STORAGE,
    SITE_POPUPS,
    SITE_AUTOPLAY,
    SITE_DARKEN,
    SITE_DESKTOP,
    GLOBAL_ADDRESS_BAR_POSITION,
    GLOBAL_SEARCH_ENGINE,
    GLOBAL_DARKEN,
    GLOBAL_DESKTOP,
    GLOBAL_LOCATION,
    GLOBAL_CAMERA,
    GLOBAL_MICROPHONE,
    GLOBAL_JAVASCRIPT,
    GLOBAL_LOAD_IMAGES,
    GLOBAL_COOKIE,
    GLOBAL_DOM_STORAGE,
    GLOBAL_POPUPS,
    GLOBAL_AUTOPLAY
}

private enum class TextZoomDialogTarget {
    SITE,
    GLOBAL
}

class SiteSettingsFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    SiteSettingsScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.setImmersiveBrowserMode(true)
    }

    @Composable
    private fun SiteSettingsScreen() {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val mainHandler = remember { Handler(Looper.getMainLooper()) }
        val normalizedHost = remember(arguments) {
            BrowserSiteSettings.normalizeHost(arguments?.getString(ARG_SITE_HOST))
        }

        var refreshVersion by remember { mutableIntStateOf(0) }
        var activeChoiceDialog by remember { mutableStateOf<SiteChoiceTarget?>(null) }
        var activeTextZoomDialog by remember { mutableStateOf<TextZoomDialogTarget?>(null) }
        var draftTextZoom by remember { mutableIntStateOf(100) }

        fun bumpRefresh() {
            refreshVersion++
        }

        // Global defaults snapshot
        val globalAddressBar = remember(refreshVersion) { HailData.browserAddressBarPosition }
        val globalEngine = remember(refreshVersion) { HailData.browserSearchEngine }
        val globalDarken = remember(refreshVersion) { HailData.browserDarkenPages }
        val globalTextZoom = remember(refreshVersion) { HailData.browserTextZoom }
        val globalDesktop = remember(refreshVersion) { HailData.browserDesktopMode }
        val globalLocation = remember(refreshVersion) {
            BrowserSiteSettings.normalizePermissionMode(HailData.browserLocationMode)
        }
        val globalCamera = remember(refreshVersion) {
            BrowserSiteSettings.normalizePermissionMode(HailData.browserCameraMode)
        }
        val globalMicrophone = remember(refreshVersion) {
            BrowserSiteSettings.normalizePermissionMode(HailData.browserMicrophoneMode)
        }
        val globalJs = remember(refreshVersion) { HailData.browserJavascriptEnabled }
        val globalImages = remember(refreshVersion) { HailData.browserLoadImages }
        val globalCookie = remember(refreshVersion) {
            BrowserSiteSettings.normalizeCookieMode(HailData.browserCookieMode)
        }
        val globalDomStorage = remember(refreshVersion) { HailData.browserDomStorage }
        val globalPopups = remember(refreshVersion) { HailData.browserPopupsEnabled }
        val globalAutoplay = remember(refreshVersion) { HailData.browserAutoplayEnabled }

        // Per-site overrides for normalizedHost
        val siteLocationOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let {
                HailData.getSiteStringOverride(it, HailData.SITE_SETTING_LOCATION)
                    ?.takeIf { mode -> mode in HailData.BROWSER_PERMISSION_MODES }
            }
        }
        val siteCameraOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let {
                HailData.getSiteStringOverride(it, HailData.SITE_SETTING_CAMERA)
                    ?.takeIf { mode -> mode in HailData.BROWSER_PERMISSION_MODES }
            }
        }
        val siteMicrophoneOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let {
                HailData.getSiteStringOverride(it, HailData.SITE_SETTING_MICROPHONE)
                    ?.takeIf { mode -> mode in HailData.BROWSER_PERMISSION_MODES }
            }
        }
        val siteJsOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteBooleanOverride(it, HailData.SITE_SETTING_JAVASCRIPT) }
        }
        val siteImagesOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteBooleanOverride(it, HailData.SITE_SETTING_LOAD_IMAGES) }
        }
        val siteCookieOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let {
                HailData.getSiteStringOverride(it, HailData.SITE_SETTING_COOKIE_MODE)
                    ?.let { mode -> BrowserSiteSettings.normalizeCookieMode(mode) }
            }
        }
        val siteDomStorageOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteBooleanOverride(it, HailData.SITE_SETTING_DOM_STORAGE) }
        }
        val sitePopupsOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteBooleanOverride(it, HailData.SITE_SETTING_POPUPS) }
        }
        val siteAutoplayOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteBooleanOverride(it, HailData.SITE_SETTING_AUTOPLAY) }
        }
        val siteDarkenOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let {
                HailData.getSiteStringOverride(it, HailData.SITE_SETTING_DARKEN_PAGES)
                    ?.takeIf { mode -> mode in HailData.BROWSER_DARKEN_MODES }
            }
        }
        val siteTextZoomOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteIntOverride(it, HailData.SITE_SETTING_TEXT_ZOOM) }
        }
        val siteDesktopOverride = remember(normalizedHost, refreshVersion) {
            normalizedHost?.let { HailData.getSiteBooleanOverride(it, HailData.SITE_SETTING_DESKTOP_MODE) }
        }
        val hasCurrentHostOverrides = remember(normalizedHost, refreshVersion) {
            normalizedHost != null && HailData.hasAnySiteOverride(normalizedHost)
        }
        val hostsWithOverrides = remember(refreshVersion) {
            HailData.getBrowserHostsWithOverrides()
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
        ) {
            // Flush Top Header Bar (matches BrowserFragment immersive chrome)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = colors.glassPanel,
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { findNavController().navigateUp() },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = null,
                            tint = colors.accent
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.browser_site_settings_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (normalizedHost != null) {
                            Text(
                                text = normalizedHost,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Section 1: This site
                item(key = "this_site") {
                    GlassCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.browser_site_this_site),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )
                            if (normalizedHost == null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = stringResource(R.string.browser_site_no_site_loaded),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.browser_site_no_site_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = normalizedHost,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                // Permissions
                                CategorySubheading(stringResource(R.string.browser_site_category_permissions))

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_location),
                                    subtitle = siteSummary(
                                        isCustom = siteLocationOverride != null,
                                        effectiveLabel = permissionModeLabel(siteLocationOverride ?: globalLocation)
                                    ),
                                    isCustom = siteLocationOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_LOCATION }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_camera),
                                    subtitle = siteSummary(
                                        isCustom = siteCameraOverride != null,
                                        effectiveLabel = permissionModeLabel(siteCameraOverride ?: globalCamera)
                                    ),
                                    isCustom = siteCameraOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_CAMERA }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_microphone),
                                    subtitle = siteSummary(
                                        isCustom = siteMicrophoneOverride != null,
                                        effectiveLabel = permissionModeLabel(siteMicrophoneOverride ?: globalMicrophone)
                                    ),
                                    isCustom = siteMicrophoneOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_MICROPHONE }
                                )

                                // Content
                                CategorySubheading(stringResource(R.string.browser_site_category_content))

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_javascript),
                                    subtitle = siteSummary(
                                        isCustom = siteJsOverride != null,
                                        effectiveLabel = allowBlockLabel(siteJsOverride ?: globalJs)
                                    ),
                                    isCustom = siteJsOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_JAVASCRIPT }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_load_images),
                                    subtitle = siteSummary(
                                        isCustom = siteImagesOverride != null,
                                        effectiveLabel = allowBlockLabel(siteImagesOverride ?: globalImages)
                                    ),
                                    isCustom = siteImagesOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_LOAD_IMAGES }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_cookies),
                                    subtitle = siteSummary(
                                        isCustom = siteCookieOverride != null,
                                        effectiveLabel = cookieModeLabel(siteCookieOverride ?: globalCookie)
                                    ),
                                    isCustom = siteCookieOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_COOKIE }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_dom_storage),
                                    subtitle = siteSummary(
                                        isCustom = siteDomStorageOverride != null,
                                        effectiveLabel = allowBlockLabel(siteDomStorageOverride ?: globalDomStorage)
                                    ),
                                    isCustom = siteDomStorageOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_DOM_STORAGE }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_popups),
                                    subtitle = siteSummary(
                                        isCustom = sitePopupsOverride != null,
                                        effectiveLabel = allowBlockLabel(sitePopupsOverride ?: globalPopups)
                                    ),
                                    isCustom = sitePopupsOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_POPUPS }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_autoplay),
                                    subtitle = siteSummary(
                                        isCustom = siteAutoplayOverride != null,
                                        effectiveLabel = allowBlockLabel(siteAutoplayOverride ?: globalAutoplay)
                                    ),
                                    isCustom = siteAutoplayOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_AUTOPLAY }
                                )

                                // Display
                                CategorySubheading(stringResource(R.string.browser_site_category_display))

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_darken_pages),
                                    subtitle = siteSummary(
                                        isCustom = siteDarkenOverride != null,
                                        effectiveLabel = darkenModeLabel(siteDarkenOverride ?: globalDarken)
                                    ),
                                    isCustom = siteDarkenOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_DARKEN }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_text_size),
                                    subtitle = siteSummary(
                                        isCustom = siteTextZoomOverride != null,
                                        effectiveLabel = stringResource(
                                            R.string.browser_site_text_zoom_percent,
                                            (siteTextZoomOverride ?: globalTextZoom).coerceIn(50, 200)
                                        )
                                    ),
                                    isCustom = siteTextZoomOverride != null,
                                    onClick = {
                                        draftTextZoom = (siteTextZoomOverride ?: globalTextZoom).coerceIn(50, 200)
                                        activeTextZoomDialog = TextZoomDialogTarget.SITE
                                    }
                                )
                                SectionDivider()

                                ClickableSettingRow(
                                    title = stringResource(R.string.browser_site_desktop_mode),
                                    subtitle = siteSummary(
                                        isCustom = siteDesktopOverride != null,
                                        effectiveLabel = desktopModeLabel(siteDesktopOverride ?: globalDesktop)
                                    ),
                                    isCustom = siteDesktopOverride != null,
                                    onClick = { activeChoiceDialog = SiteChoiceTarget.SITE_DESKTOP }
                                )

                                Spacer(modifier = Modifier.height(14.dp))

                                OutlinedButton(
                                    onClick = {
                                        HailData.clearSiteOverrides(normalizedHost)
                                        bumpRefresh()
                                    },
                                    enabled = hasCurrentHostOverrides,
                                    modifier = Modifier.fillMaxWidth(),
                                    border = BorderStroke(
                                        1.dp,
                                        if (hasCurrentHostOverrides) colors.glassBorder else colors.glassBorder.copy(alpha = 0.35f)
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.RestartAlt,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = if (hasCurrentHostOverrides) {
                                            colors.accent
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                        }
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.browser_site_reset_this_site),
                                        color = if (hasCurrentHostOverrides) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // Section 2: Defaults for all sites
                item(key = "defaults") {
                    GlassCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.browser_site_defaults_section),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )

                            // Appearance
                            CategorySubheading(stringResource(R.string.browser_site_category_appearance))

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_address_bar_position),
                                subtitle = stringResource(
                                    R.string.browser_site_global_only_value,
                                    addressBarPositionLabel(globalAddressBar)
                                ),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_ADDRESS_BAR_POSITION }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_search_engine),
                                subtitle = stringResource(
                                    R.string.browser_site_search_engine_global_only,
                                    searchEngineLabel(globalEngine)
                                ),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_SEARCH_ENGINE }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_darken_pages),
                                subtitle = darkenModeLabel(globalDarken),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_DARKEN }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_text_size),
                                subtitle = stringResource(R.string.browser_site_text_zoom_percent, globalTextZoom),
                                isCustom = false,
                                onClick = {
                                    draftTextZoom = globalTextZoom.coerceIn(50, 200)
                                    activeTextZoomDialog = TextZoomDialogTarget.GLOBAL
                                }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_desktop_mode),
                                subtitle = desktopModeLabel(globalDesktop),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_DESKTOP }
                            )

                            // Permissions
                            CategorySubheading(stringResource(R.string.browser_site_category_permissions))

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_location),
                                subtitle = permissionModeLabel(globalLocation),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_LOCATION }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_camera),
                                subtitle = permissionModeLabel(globalCamera),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_CAMERA }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_microphone),
                                subtitle = permissionModeLabel(globalMicrophone),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_MICROPHONE }
                            )

                            // Content
                            CategorySubheading(stringResource(R.string.browser_site_category_content))

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_javascript),
                                subtitle = allowBlockLabel(globalJs),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_JAVASCRIPT }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_load_images),
                                subtitle = allowBlockLabel(globalImages),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_LOAD_IMAGES }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_cookies),
                                subtitle = cookieModeLabel(globalCookie),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_COOKIE }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_dom_storage),
                                subtitle = allowBlockLabel(globalDomStorage),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_DOM_STORAGE }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_popups),
                                subtitle = allowBlockLabel(globalPopups),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_POPUPS }
                            )
                            SectionDivider()

                            ClickableSettingRow(
                                title = stringResource(R.string.browser_site_autoplay),
                                subtitle = allowBlockLabel(globalAutoplay),
                                isCustom = false,
                                onClick = { activeChoiceDialog = SiteChoiceTarget.GLOBAL_AUTOPLAY }
                            )
                        }
                    }
                }

                // Section 3: Sites with custom settings
                item(key = "custom_hosts") {
                    GlassCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.browser_site_custom_hosts_section),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.height(10.dp))

                            if (hostsWithOverrides.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.browser_site_custom_hosts_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                hostsWithOverrides.forEachIndexed { index, host ->
                                    if (index > 0) {
                                        SectionDivider()
                                    }
                                    val overrideCount = HailData.SITE_SETTING_SUFFIXES.count { suffix ->
                                        when (suffix) {
                                            HailData.SITE_SETTING_JAVASCRIPT,
                                            HailData.SITE_SETTING_LOAD_IMAGES,
                                            HailData.SITE_SETTING_DOM_STORAGE,
                                            HailData.SITE_SETTING_DESKTOP_MODE,
                                            HailData.SITE_SETTING_POPUPS,
                                            HailData.SITE_SETTING_AUTOPLAY ->
                                                HailData.getSiteBooleanOverride(host, suffix) != null
                                            HailData.SITE_SETTING_COOKIE_MODE,
                                            HailData.SITE_SETTING_DARKEN_PAGES,
                                            HailData.SITE_SETTING_LOCATION,
                                            HailData.SITE_SETTING_CAMERA,
                                            HailData.SITE_SETTING_MICROPHONE ->
                                                HailData.getSiteStringOverride(host, suffix) != null
                                            HailData.SITE_SETTING_TEXT_ZOOM ->
                                                HailData.getSiteIntOverride(host, suffix) != null
                                            else -> false
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = host,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val meta = if (host == normalizedHost) {
                                                "${stringResource(R.string.browser_site_host_active_badge)} • ${
                                                    stringResource(R.string.browser_site_override_count, overrideCount)
                                                }"
                                            } else {
                                                stringResource(R.string.browser_site_override_count, overrideCount)
                                            }
                                            Text(
                                                text = meta,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (host == normalizedHost) {
                                                    colors.accent
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                HailData.clearSiteOverrides(host)
                                                bumpRefresh()
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteOutline,
                                                contentDescription = stringResource(
                                                    R.string.browser_site_clear_host_cd,
                                                    host
                                                ),
                                                tint = colors.danger
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Section 4: Clear browsing data
                item(key = "clear_data") {
                    GlassCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.browser_site_clear_data_section),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        BrowserSiteSettings.clearCookies {
                                            mainHandler.post {
                                                HUI.showToast(R.string.browser_site_cookies_cleared)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, colors.glassBorder)
                                ) {
                                    Text(
                                        text = stringResource(R.string.browser_site_clear_cookies),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        BrowserSiteSettings.clearCache(context) {
                                            mainHandler.post {
                                                HUI.showToast(R.string.browser_site_cache_cleared)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, colors.glassBorder)
                                ) {
                                    Text(
                                        text = stringResource(R.string.browser_site_clear_cache),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.browser_site_no_history_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Radio-choice dialog for all non-slider settings
        activeChoiceDialog?.let { target ->
            val useGlobalLabel = stringResource(R.string.browser_site_use_global_default)
            val allowLabel = stringResource(R.string.browser_site_allow)
            val blockLabel = stringResource(R.string.browser_site_block)
            val mobileLabel = stringResource(R.string.browser_site_mobile)
            val desktopLabel = stringResource(R.string.browser_site_desktop)

            val permissionOptions: List<Pair<String?, String>> =
                HailData.BROWSER_PERMISSION_MODES.map { it to permissionModeLabel(it) }
            val allowBlockOptions: List<Pair<String?, String>> =
                listOf("true" to allowLabel, "false" to blockLabel)
            val desktopOptions: List<Pair<String?, String>> =
                listOf("false" to mobileLabel, "true" to desktopLabel)
            val cookieOptions: List<Pair<String?, String>> =
                HailData.BROWSER_COOKIE_MODES.map { it to cookieModeLabel(it) }
            val darkenOptions: List<Pair<String?, String>> =
                HailData.BROWSER_DARKEN_MODES.map { it to darkenModeLabel(it) }

            val (titleRes, options, selectedKey) = when (target) {
                SiteChoiceTarget.SITE_LOCATION -> Triple(
                    R.string.browser_site_location,
                    listOf(null to useGlobalLabel) + permissionOptions,
                    siteLocationOverride
                )
                SiteChoiceTarget.SITE_CAMERA -> Triple(
                    R.string.browser_site_camera,
                    listOf(null to useGlobalLabel) + permissionOptions,
                    siteCameraOverride
                )
                SiteChoiceTarget.SITE_MICROPHONE -> Triple(
                    R.string.browser_site_microphone,
                    listOf(null to useGlobalLabel) + permissionOptions,
                    siteMicrophoneOverride
                )
                SiteChoiceTarget.SITE_JAVASCRIPT -> Triple(
                    R.string.browser_site_javascript,
                    listOf(null to useGlobalLabel) + allowBlockOptions,
                    siteJsOverride?.toChoiceKey()
                )
                SiteChoiceTarget.SITE_LOAD_IMAGES -> Triple(
                    R.string.browser_site_load_images,
                    listOf(null to useGlobalLabel) + allowBlockOptions,
                    siteImagesOverride?.toChoiceKey()
                )
                SiteChoiceTarget.SITE_COOKIE -> Triple(
                    R.string.browser_site_cookies,
                    listOf(null to useGlobalLabel) + cookieOptions,
                    siteCookieOverride
                )
                SiteChoiceTarget.SITE_DOM_STORAGE -> Triple(
                    R.string.browser_site_dom_storage,
                    listOf(null to useGlobalLabel) + allowBlockOptions,
                    siteDomStorageOverride?.toChoiceKey()
                )
                SiteChoiceTarget.SITE_POPUPS -> Triple(
                    R.string.browser_site_popups,
                    listOf(null to useGlobalLabel) + allowBlockOptions,
                    sitePopupsOverride?.toChoiceKey()
                )
                SiteChoiceTarget.SITE_AUTOPLAY -> Triple(
                    R.string.browser_site_autoplay,
                    listOf(null to useGlobalLabel) + allowBlockOptions,
                    siteAutoplayOverride?.toChoiceKey()
                )
                SiteChoiceTarget.SITE_DARKEN -> Triple(
                    R.string.browser_site_darken_pages,
                    listOf(null to useGlobalLabel) + darkenOptions,
                    siteDarkenOverride
                )
                SiteChoiceTarget.SITE_DESKTOP -> Triple(
                    R.string.browser_site_desktop_mode,
                    listOf(null to useGlobalLabel) + desktopOptions,
                    siteDesktopOverride?.toChoiceKey()
                )
                SiteChoiceTarget.GLOBAL_ADDRESS_BAR_POSITION -> Triple(
                    R.string.browser_site_address_bar_position,
                    HailData.BROWSER_ADDRESS_BAR_POSITIONS.map {
                        it as String? to addressBarPositionLabel(it)
                    },
                    globalAddressBar
                )
                SiteChoiceTarget.GLOBAL_SEARCH_ENGINE -> Triple(
                    R.string.browser_search_engine,
                    HailData.BROWSER_SEARCH_ENGINES.map { it as String? to searchEngineLabel(it) },
                    globalEngine
                )
                SiteChoiceTarget.GLOBAL_DARKEN -> Triple(
                    R.string.browser_site_darken_pages,
                    darkenOptions,
                    globalDarken
                )
                SiteChoiceTarget.GLOBAL_DESKTOP -> Triple(
                    R.string.browser_site_desktop_mode,
                    desktopOptions,
                    globalDesktop.toChoiceKey()
                )
                SiteChoiceTarget.GLOBAL_LOCATION -> Triple(
                    R.string.browser_site_location,
                    permissionOptions,
                    globalLocation
                )
                SiteChoiceTarget.GLOBAL_CAMERA -> Triple(
                    R.string.browser_site_camera,
                    permissionOptions,
                    globalCamera
                )
                SiteChoiceTarget.GLOBAL_MICROPHONE -> Triple(
                    R.string.browser_site_microphone,
                    permissionOptions,
                    globalMicrophone
                )
                SiteChoiceTarget.GLOBAL_JAVASCRIPT -> Triple(
                    R.string.browser_site_javascript,
                    allowBlockOptions,
                    globalJs.toChoiceKey()
                )
                SiteChoiceTarget.GLOBAL_LOAD_IMAGES -> Triple(
                    R.string.browser_site_load_images,
                    allowBlockOptions,
                    globalImages.toChoiceKey()
                )
                SiteChoiceTarget.GLOBAL_COOKIE -> Triple(
                    R.string.browser_site_cookies,
                    cookieOptions,
                    globalCookie
                )
                SiteChoiceTarget.GLOBAL_DOM_STORAGE -> Triple(
                    R.string.browser_site_dom_storage,
                    allowBlockOptions,
                    globalDomStorage.toChoiceKey()
                )
                SiteChoiceTarget.GLOBAL_POPUPS -> Triple(
                    R.string.browser_site_popups,
                    allowBlockOptions,
                    globalPopups.toChoiceKey()
                )
                SiteChoiceTarget.GLOBAL_AUTOPLAY -> Triple(
                    R.string.browser_site_autoplay,
                    allowBlockOptions,
                    globalAutoplay.toChoiceKey()
                )
            }

            AlertDialog(
                containerColor = colors.glassDialog,
                tonalElevation = 0.dp,
                modifier = Modifier.border(
                    BorderStroke(1.dp, colors.glassBorderStrong),
                    RoundedCornerShape(24.dp)
                ),
                onDismissRequest = { activeChoiceDialog = null },
                title = {
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        options.forEach { (key, label) ->
                            val selected = key == selectedKey
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        when (target) {
                                            SiteChoiceTarget.SITE_LOCATION -> if (normalizedHost != null) {
                                                HailData.setSiteStringOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_LOCATION,
                                                    key
                                                )
                                            }
                                            SiteChoiceTarget.SITE_CAMERA -> if (normalizedHost != null) {
                                                HailData.setSiteStringOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_CAMERA,
                                                    key
                                                )
                                            }
                                            SiteChoiceTarget.SITE_MICROPHONE -> if (normalizedHost != null) {
                                                HailData.setSiteStringOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_MICROPHONE,
                                                    key
                                                )
                                            }
                                            SiteChoiceTarget.SITE_JAVASCRIPT -> if (normalizedHost != null) {
                                                HailData.setSiteBooleanOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_JAVASCRIPT,
                                                    key.toBooleanOrNull()
                                                )
                                            }
                                            SiteChoiceTarget.SITE_LOAD_IMAGES -> if (normalizedHost != null) {
                                                HailData.setSiteBooleanOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_LOAD_IMAGES,
                                                    key.toBooleanOrNull()
                                                )
                                            }
                                            SiteChoiceTarget.SITE_COOKIE -> if (normalizedHost != null) {
                                                HailData.setSiteStringOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_COOKIE_MODE,
                                                    key
                                                )
                                            }
                                            SiteChoiceTarget.SITE_DOM_STORAGE -> if (normalizedHost != null) {
                                                HailData.setSiteBooleanOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_DOM_STORAGE,
                                                    key.toBooleanOrNull()
                                                )
                                            }
                                            SiteChoiceTarget.SITE_POPUPS -> if (normalizedHost != null) {
                                                HailData.setSiteBooleanOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_POPUPS,
                                                    key.toBooleanOrNull()
                                                )
                                            }
                                            SiteChoiceTarget.SITE_AUTOPLAY -> if (normalizedHost != null) {
                                                HailData.setSiteBooleanOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_AUTOPLAY,
                                                    key.toBooleanOrNull()
                                                )
                                            }
                                            SiteChoiceTarget.SITE_DARKEN -> if (normalizedHost != null) {
                                                HailData.setSiteStringOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_DARKEN_PAGES,
                                                    key
                                                )
                                            }
                                            SiteChoiceTarget.SITE_DESKTOP -> if (normalizedHost != null) {
                                                HailData.setSiteBooleanOverride(
                                                    normalizedHost,
                                                    HailData.SITE_SETTING_DESKTOP_MODE,
                                                    key.toBooleanOrNull()
                                                )
                                            }
                                            SiteChoiceTarget.GLOBAL_ADDRESS_BAR_POSITION -> if (key != null) {
                                                HailData.browserAddressBarPosition = key
                                            }
                                            SiteChoiceTarget.GLOBAL_SEARCH_ENGINE -> if (key != null) {
                                                HailData.browserSearchEngine = key
                                            }
                                            SiteChoiceTarget.GLOBAL_DARKEN -> if (key != null) {
                                                HailData.browserDarkenPages = key
                                            }
                                            SiteChoiceTarget.GLOBAL_DESKTOP -> {
                                                key.toBooleanOrNull()?.let { HailData.browserDesktopMode = it }
                                            }
                                            SiteChoiceTarget.GLOBAL_LOCATION -> if (key != null) {
                                                HailData.browserLocationMode = key
                                            }
                                            SiteChoiceTarget.GLOBAL_CAMERA -> if (key != null) {
                                                HailData.browserCameraMode = key
                                            }
                                            SiteChoiceTarget.GLOBAL_MICROPHONE -> if (key != null) {
                                                HailData.browserMicrophoneMode = key
                                            }
                                            SiteChoiceTarget.GLOBAL_JAVASCRIPT -> {
                                                key.toBooleanOrNull()?.let { HailData.browserJavascriptEnabled = it }
                                            }
                                            SiteChoiceTarget.GLOBAL_LOAD_IMAGES -> {
                                                key.toBooleanOrNull()?.let { HailData.browserLoadImages = it }
                                            }
                                            SiteChoiceTarget.GLOBAL_COOKIE -> if (key != null) {
                                                HailData.browserCookieMode = key
                                            }
                                            SiteChoiceTarget.GLOBAL_DOM_STORAGE -> {
                                                key.toBooleanOrNull()?.let { HailData.browserDomStorage = it }
                                            }
                                            SiteChoiceTarget.GLOBAL_POPUPS -> {
                                                key.toBooleanOrNull()?.let { HailData.browserPopupsEnabled = it }
                                            }
                                            SiteChoiceTarget.GLOBAL_AUTOPLAY -> {
                                                key.toBooleanOrNull()?.let { HailData.browserAutoplayEnabled = it }
                                            }
                                        }
                                        bumpRefresh()
                                        activeChoiceDialog = null
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = colors.accent,
                                        unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) colors.accent else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeChoiceDialog = null }) {
                        Text(
                            text = stringResource(android.R.string.cancel),
                            color = colors.accent
                        )
                    }
                }
            )
        }

        // Text size slider dialog (for This site or Global defaults)
        activeTextZoomDialog?.let { zoomTarget ->
            AlertDialog(
                containerColor = colors.glassDialog,
                tonalElevation = 0.dp,
                modifier = Modifier.border(
                    BorderStroke(1.dp, colors.glassBorderStrong),
                    RoundedCornerShape(24.dp)
                ),
                onDismissRequest = { activeTextZoomDialog = null },
                title = {
                    Text(
                        text = stringResource(R.string.browser_site_text_size),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.browser_site_text_zoom_percent, draftTextZoom),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Slider(
                            value = draftTextZoom.coerceIn(50, 200).toFloat(),
                            onValueChange = { raw ->
                                draftTextZoom = ((raw / 10f).roundToInt() * 10).coerceIn(50, 200)
                            },
                            valueRange = 50f..200f,
                            steps = 14,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent
                            )
                        )
                        if (zoomTarget == TextZoomDialogTarget.SITE && normalizedHost != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    HailData.setSiteIntOverride(
                                        normalizedHost,
                                        HailData.SITE_SETTING_TEXT_ZOOM,
                                        null
                                    )
                                    bumpRefresh()
                                    activeTextZoomDialog = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(1.dp, colors.glassBorder)
                            ) {
                                Text(
                                    text = stringResource(R.string.browser_site_use_global_default),
                                    color = colors.accent
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (zoomTarget == TextZoomDialogTarget.SITE && normalizedHost != null) {
                                HailData.setSiteIntOverride(
                                    normalizedHost,
                                    HailData.SITE_SETTING_TEXT_ZOOM,
                                    draftTextZoom
                                )
                            } else {
                                HailData.browserTextZoom = draftTextZoom
                            }
                            bumpRefresh()
                            activeTextZoomDialog = null
                        }
                    ) {
                        Text(
                            text = stringResource(android.R.string.ok),
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { activeTextZoomDialog = null }) {
                        Text(
                            text = stringResource(android.R.string.cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    }

    @Composable
    private fun CategorySubheading(title: String) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = SanctumTheme.colors.accent
        )
        Spacer(modifier = Modifier.height(4.dp))
    }

    @Composable
    private fun SectionDivider() {
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            color = SanctumTheme.colors.glassBorder.copy(alpha = 0.45f)
        )
    }

    @Composable
    private fun ClickableSettingRow(
        title: String,
        subtitle: String,
        isCustom: Boolean,
        onClick: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isCustom) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    @Composable
    private fun siteSummary(isCustom: Boolean, effectiveLabel: String): String =
        if (isCustom) {
            stringResource(R.string.browser_site_custom_value, effectiveLabel)
        } else {
            stringResource(R.string.browser_site_using_global_value, effectiveLabel)
        }

    @Composable
    private fun allowBlockLabel(allowed: Boolean): String =
        stringResource(if (allowed) R.string.browser_site_allow else R.string.browser_site_block)

    @Composable
    private fun desktopModeLabel(desktop: Boolean): String =
        stringResource(if (desktop) R.string.browser_site_desktop else R.string.browser_site_mobile)

    @Composable
    private fun permissionModeLabel(mode: String): String = when (BrowserSiteSettings.normalizePermissionMode(mode)) {
        HailData.PERM_ALLOW -> stringResource(R.string.browser_site_allow)
        HailData.PERM_BLOCK -> stringResource(R.string.browser_site_block)
        else -> stringResource(R.string.browser_site_ask)
    }

    @Composable
    private fun addressBarPositionLabel(position: String): String = when (position) {
        HailData.ADDRESS_BAR_BOTTOM -> stringResource(R.string.browser_site_address_bar_bottom)
        else -> stringResource(R.string.browser_site_address_bar_top)
    }

    @Composable
    private fun cookieModeLabel(mode: String): String = when (BrowserSiteSettings.normalizeCookieMode(mode)) {
        HailData.COOKIE_MODE_BLOCK_THIRD_PARTY -> stringResource(R.string.browser_site_cookie_block_third_party)
        HailData.COOKIE_MODE_BLOCK_ALL -> stringResource(R.string.browser_site_cookie_block_all)
        else -> stringResource(R.string.browser_site_cookie_accept_all)
    }

    @Composable
    private fun darkenModeLabel(mode: String): String = when (mode) {
        HailData.DARKEN_ALWAYS_DARK -> stringResource(R.string.browser_site_darken_always_dark)
        HailData.DARKEN_OFF -> stringResource(R.string.browser_site_darken_off)
        else -> stringResource(R.string.browser_site_darken_follow_theme)
    }

    private fun searchEngineLabel(engine: String): String = when (engine) {
        HailData.SEARCH_ENGINE_GOOGLE -> "Google"
        HailData.SEARCH_ENGINE_BING -> "Bing"
        HailData.SEARCH_ENGINE_BRAVE -> "Brave"
        else -> "DuckDuckGo"
    }

    private fun Boolean.toChoiceKey(): String = if (this) "true" else "false"

    private fun String?.toBooleanOrNull(): Boolean? = when (this) {
        "true" -> true
        "false" -> false
        else -> null
    }

    companion object {
        const val ARG_SITE_HOST = "siteHost"
    }
}
