package com.sanctum.tower.ui.about

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.*
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HUI
import java.text.SimpleDateFormat

class AboutFragment : MainFragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    AboutScreen(HPackages.getUnhiddenPackageInfoOrNull(app.packageName)?.firstInstallTime ?: 0L)
                }
            }
        }

    @Preview(showBackground = true)
    @Composable
    fun PreviewAboutScreen() = AppTheme { AboutScreen(System.currentTimeMillis()) }

    @Composable
    private fun AboutScreen(installTime: Long) {
        var openLicenseDialog by remember { mutableStateOf(false) }
        if (openLicenseDialog) LicenseDialog { openLicenseDialog = false }
        val colors = SanctumTheme.colors
        val secondary = MaterialTheme.colorScheme.secondary
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(state = rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dimensionResource(R.dimen.header_height))
                    .padding(horizontal = dimensionResource(R.dimen.padding_medium)),
                shape = RoundedCornerShape(16.dp),
                color = colors.glassPanel,
                border = BorderStroke(1.dp, colors.glassBorderStrong),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Geometric Halo Motif (crisp vector strokes, zero blur)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width / 2f, size.height * 0.42f)
                        drawCircle(
                            color = colors.accentSoft.copy(alpha = 0.22f),
                            radius = size.minDimension * 0.46f,
                            center = center,
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                        drawArc(
                            color = colors.accent.copy(alpha = 0.34f),
                            startAngle = -35f,
                            sweepAngle = 210f,
                            useCenter = false,
                            topLeft = Offset(center.x - 52.dp.toPx(), center.y - 52.dp.toPx()),
                            size = Size(104.dp.toPx(), 104.dp.toPx()),
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = secondary.copy(alpha = 0.25f),
                            startAngle = 155f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(center.x - 62.dp.toPx(), center.y - 62.dp.toPx()),
                            size = Size(124.dp.toPx(), 124.dp.toPx()),
                            style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(
                            dimensionResource(R.dimen.padding_extra_small), Alignment.CenterVertically
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_launcher_foreground),
                            contentDescription = null,
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF0A1224), CircleShape)
                                .border(1.dp, colors.glassBorderStrong, CircleShape),
                            contentScale = ContentScale.Fit
                        )
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.app_slogan),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            GlassCard {
                InfoRow(
                    icon = Icons.Outlined.Update,
                    title = R.string.label_version,
                    desc = HailData.VERSION,
                    onClick = {
                        HUI.copyText(HailData.VERSION)
                        HUI.showToast(R.string.msg_text_copied, HailData.VERSION)
                    }
                )
                HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.35f))
                InfoRow(
                    icon = Icons.Outlined.InstallMobile,
                    title = R.string.label_time,
                    desc = SimpleDateFormat.getDateInstance().format(installTime)
                )
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium)))
            GlassCard {
                InfoRow(
                    icon = Icons.Outlined.VerifiedUser,
                    title = R.string.title_gpl_notice,
                    desc = stringResource(R.string.msg_gpl_notice)
                )
                HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.35f))
                InfoRow(
                    icon = Icons.Outlined.Description,
                    title = R.string.action_licenses,
                    onClick = { openLicenseDialog = true }
                )
            }
            Spacer(modifier = Modifier.height(dimensionResource(R.dimen.padding_medium) + rememberBottomDockPaddingDp()))
        }
    }

    @Composable
    private fun GlassCard(content: @Composable ColumnScope.() -> Unit) {
        val colors = SanctumTheme.colors
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = dimensionResource(R.dimen.padding_medium)),
            shape = RoundedCornerShape(16.dp),
            color = colors.glassPanel,
            border = BorderStroke(1.dp, colors.glassBorder),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(content = content)
        }
    }

    @Composable
    private fun InfoRow(
        icon: ImageVector,
        @StringRes title: Int,
        desc: String? = null,
        onClick: (() -> Unit)? = null
    ) = Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = dimensionResource(if (desc == null) R.dimen.padding_medium else R.dimen.padding_small)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SanctumTheme.colors.accent,
            modifier = Modifier.padding(horizontal = dimensionResource(R.dimen.padding_medium))
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = dimensionResource(R.dimen.padding_medium))
        ) {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (desc != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun LicenseDialog(onDismiss: () -> Unit) {
        val colors = SanctumTheme.colors
        AlertDialog(
            containerColor = colors.glassDialog,
            tonalElevation = 0.dp,
            modifier = Modifier.border(BorderStroke(1.dp, colors.glassBorderStrong), RoundedCornerShape(24.dp)),
            title = { Text(text = stringResource(R.string.action_licenses)) },
            text = {
                SelectionContainer {
                    val licensesText = remember {
                        resources.openRawResource(R.raw.licenses).bufferedReader().use { it.readText() }
                    }
                    Text(
                        text = licensesText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.verticalScroll(state = rememberScrollState())
                    )
                }
            },
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(android.R.string.ok))
                }
            }
        )
    }
}