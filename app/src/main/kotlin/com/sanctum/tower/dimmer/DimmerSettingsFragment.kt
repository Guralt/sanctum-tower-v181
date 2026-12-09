package com.sanctum.tower.dimmer

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickAccessibilityService
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.main.rememberBottomDockPaddingDp
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.HUI
import kotlin.math.roundToInt

class DimmerSettingsFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    DimmerSettingsScreen(lifecycleOwner = viewLifecycleOwner)
                }
            }
        }
    }
}

@Composable
private fun DimmerSettingsScreen(lifecycleOwner: LifecycleOwner) {
    val context = LocalContext.current
    val colors = SanctumTheme.colors
    val bottomDockPadding = rememberBottomDockPaddingDp()

    LaunchedEffect(Unit) {
        DimmerPreferences.getConfig(context)
    }

    val config by DimmerPreferences.configFlow.collectAsState()
    val runtime by DimmerPreferences.runtimeFlow.collectAsState()

    var a11yRunning by remember { mutableStateOf(AutoClickAccessibilityService.isRunning()) }
    var a11yEnabled by remember { mutableStateOf(AutoClickPermissions.isAccessibilityEnabled(context)) }
    var overlayAttachable by remember {
        mutableStateOf(AutoClickPermissions.checkOverlayAttachable(context).attachable)
    }

    fun refreshPermissions() {
        a11yRunning = AutoClickAccessibilityService.isRunning()
        a11yEnabled = AutoClickPermissions.isAccessibilityEnabled(context)
        overlayAttachable = AutoClickPermissions.checkOverlayAttachable(context).attachable
        if (runtime.isActive) {
            DimmerService.onAccessibilityStateChanged(context)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Status & Master Toggle Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.glassPanel,
            border = BorderStroke(1.dp, if (runtime.isActive) colors.accent else colors.glassBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.chipBg,
                    border = BorderStroke(1.dp, colors.glassBorder)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Visibility,
                            contentDescription = null,
                            tint = if (runtime.isActive) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dimmer_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(3.dp))
                    val statusText = when {
                        !runtime.isActive -> stringResource(R.string.dimmer_status_off)
                        runtime.activeMode == DimmerOverlayMode.ACCESSIBILITY_SYSTEM ->
                            stringResource(R.string.dimmer_status_active_system, config.intensityPercent)
                        else ->
                            stringResource(R.string.dimmer_status_active_standard, config.intensityPercent)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (runtime.isActive) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (runtime.isActive) {
                            DimmerService.stop(context)
                        } else {
                            if (DimmerService.canStartInCurrentMode(context)) {
                                DimmerService.start(context)
                            } else {
                                HUI.showToast(
                                    if (config.useAccessibilityOverlay) {
                                        R.string.dimmer_accessibility_or_overlay_missing
                                    } else {
                                        R.string.dimmer_overlay_permission_missing
                                    },
                                    isLengthLong = true
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (runtime.isActive) colors.danger else colors.accent,
                        contentColor = if (runtime.isActive) Color.White else colors.onAccent
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (runtime.isActive) R.string.dimmer_turn_off else R.string.dimmer_turn_on
                        ),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Intensity Slider & Live Preview Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.glassPanel,
            border = BorderStroke(1.dp, colors.glassBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.BrightnessMedium,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.dimmer_intensity_label),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.chipBg,
                        border = BorderStroke(1.dp, colors.glassBorder)
                    ) {
                        Text(
                            text = "${config.intensityPercent}%",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Live visual swatch simulating current vignette / full dim appearance
                DimmerPreviewSwatch(
                    style = config.style,
                    intensityPercent = config.intensityPercent
                )

                Spacer(Modifier.height(10.dp))

                Slider(
                    value = config.intensityPercent.toFloat(),
                    onValueChange = { raw ->
                        val next = raw.roundToInt().coerceIn(
                            DimmerPreferences.MIN_INTENSITY,
                            DimmerPreferences.MAX_INTENSITY
                        )
                        if (next != config.intensityPercent) {
                            DimmerPreferences.updateConfig(context) { it.copy(intensityPercent = next) }
                            DimmerService.onConfigUpdated(context)
                        }
                    },
                    valueRange = DimmerPreferences.MIN_INTENSITY.toFloat()..DimmerPreferences.MAX_INTENSITY.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.disabledTrack
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${DimmerPreferences.MIN_INTENSITY}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${DimmerPreferences.MAX_INTENSITY}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Overlay Style Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.glassPanel,
            border = BorderStroke(1.dp, colors.glassBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.dimmer_style_section_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StyleChoiceCard(
                        modifier = Modifier.weight(1f),
                        title = stringResource(R.string.dimmer_style_vignette),
                        subtitle = stringResource(R.string.dimmer_style_vignette_desc),
                        selected = config.style == DimmerStyle.EDGE_VIGNETTE,
                        onClick = {
                            DimmerPreferences.updateConfig(context) {
                                it.copy(style = DimmerStyle.EDGE_VIGNETTE)
                            }
                            DimmerService.onConfigUpdated(context)
                        }
                    )
                    StyleChoiceCard(
                        modifier = Modifier.weight(1f),
                        title = stringResource(R.string.dimmer_style_full),
                        subtitle = stringResource(R.string.dimmer_style_full_desc),
                        selected = config.style == DimmerStyle.FULL_DIM,
                        onClick = {
                            DimmerPreferences.updateConfig(context) {
                                it.copy(style = DimmerStyle.FULL_DIM)
                            }
                            DimmerService.onConfigUpdated(context)
                        }
                    )
                }
            }
        }

        // Overlay Layer & Permissions Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.glassPanel,
            border = BorderStroke(1.dp, colors.glassBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.dimmer_mode_section_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.dimmer_use_a11y_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.dimmer_use_a11y_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = config.useAccessibilityOverlay,
                        onCheckedChange = { enabled ->
                            DimmerPreferences.updateConfig(context) {
                                it.copy(useAccessibilityOverlay = enabled)
                            }
                            if (runtime.isActive) {
                                DimmerService.onConfigUpdated(context)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccent,
                            checkedTrackColor = colors.accent
                        )
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val a11yReady = a11yRunning || a11yEnabled
                    Text(
                        text = stringResource(
                            if (a11yReady) R.string.dimmer_perm_a11y_ready
                            else R.string.dimmer_perm_a11y_needed
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (a11yReady) colors.success else colors.warningAmber,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { AutoClickPermissions.openAccessibilitySettings(context) },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.glassBorder),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.dimmer_open_a11y_settings),
                            fontSize = 12.sp
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = colors.glassBorder.copy(alpha = 0.45f)
                )

                Text(
                    text = stringResource(R.string.dimmer_standard_overlay_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.dimmer_standard_overlay_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(
                            if (overlayAttachable) R.string.dimmer_perm_overlay_granted
                            else R.string.dimmer_perm_overlay_needed
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (overlayAttachable) colors.success else colors.danger,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { AutoClickPermissions.openOemFloatingWindowSettings(context) },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.glassBorder),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.dimmer_open_overlay_settings),
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(bottomDockPadding + 20.dp))
    }
}

@Composable
private fun DimmerPreviewSwatch(
    style: DimmerStyle,
    intensityPercent: Int
) {
    val colors = SanctumTheme.colors
    val alpha = (intensityPercent.coerceIn(
        DimmerPreferences.MIN_INTENSITY,
        DimmerPreferences.MAX_INTENSITY
    ) / 100f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, colors.glassBorder, RoundedCornerShape(12.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF4CA8E0), Color(0xFFAADAF7), Color(0xFFF0F7FC))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(R.string.dimmer_preview_sample),
            color = Color(0xFF0A1E36),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelLarge
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (style == DimmerStyle.FULL_DIM) {
                drawRect(Color.Black.copy(alpha = alpha))
            } else {
                val radius = maxOf(size.width, size.height) * 0.65f
                drawRect(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Black.copy(alpha = alpha * 0.12f),
                            0.45f to Color.Black.copy(alpha = alpha * 0.24f),
                            0.78f to Color.Black.copy(alpha = alpha * 0.68f),
                            1.0f to Color.Black.copy(alpha = alpha)
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                        radius = radius
                    )
                )
            }
        }
    }
}

@Composable
private fun StyleChoiceCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = SanctumTheme.colors
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.chipBg else colors.glassPanelElevated,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.glassBorder
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) colors.accent else MaterialTheme.colorScheme.onSurface
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
