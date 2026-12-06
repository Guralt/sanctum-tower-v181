package com.sanctum.tower.vpn.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sanctum.tower.R
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.model.SplitTunnelParseBatchResult
import com.sanctum.tower.vpn.model.SplitTunnelRuleValidator
import com.sanctum.tower.vpn.model.SplitTunnelTargetKind
import com.sanctum.tower.vpn.service.SanctumVpnService
import com.sanctum.tower.vpn.storage.VpnVault

class SplitTunnelListFragment : MainFragment() {

    companion object {
        const val ARG_LIST_TYPE = "listType"
        const val TYPE_WHITELIST = "whitelist"
        const val TYPE_BLOCKLIST = "blocklist"
    }

    private lateinit var vault: VpnVault

    private val isBlocklist: Boolean
        get() = arguments?.getString(ARG_LIST_TYPE) == TYPE_BLOCKLIST

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        vault = VpnVault.get(requireContext())
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    SplitTunnelListScreen(isBlocklist = isBlocklist)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activity.supportActionBar?.title = getString(
            if (isBlocklist) R.string.vpn_split_blocklist else R.string.vpn_split_whitelist
        )
    }

    @Composable
    private fun SplitTunnelListScreen(isBlocklist: Boolean) {
        val context = LocalContext.current
        var entries by remember(isBlocklist) {
            val s = vault.getSettings()
            mutableStateOf(if (isBlocklist) s.splitTunnelBlocklist else s.splitTunnelWhitelist)
        }
        var inputText by remember { mutableStateOf("") }
        var errorMessage by remember { mutableStateOf<String?>(null) }

        fun persistEntries(updated: List<String>) {
            if (updated == entries) return
            entries = updated
            val current = vault.getSettings()
            val next = if (isBlocklist) {
                current.copy(splitTunnelBlocklist = updated)
            } else {
                current.copy(splitTunnelWhitelist = updated)
            }
            if (next != current) {
                vault.saveSettings(next)
                SanctumVpnService.reapplySplitTunnelIfActive(context)
            }
        }

        fun tryAddEntries() {
            val trimmed = inputText.trim()
            if (trimmed.isEmpty()) return

            when (val parsed = SplitTunnelRuleValidator.parseBatch(trimmed)) {
                is SplitTunnelParseBatchResult.Invalid -> {
                    errorMessage = context.getString(R.string.vpn_split_invalid_entry, parsed.badToken)
                }

                is SplitTunnelParseBatchResult.Success -> {
                    val existing = entries.toHashSet()
                    val newItems = parsed.entries.map { it.normalized }.filter { it !in existing }
                    if (newItems.isEmpty()) {
                        val firstDup = parsed.entries.firstOrNull()?.normalized ?: trimmed
                        errorMessage = context.getString(R.string.vpn_split_duplicate_entry, firstDup)
                    } else {
                        persistEntries(entries + newItems)
                        inputText = ""
                        errorMessage = null
                    }
                }
            }
        }

        val colors = SanctumTheme.colors
        val bottomDockPadding = rememberBottomDockPaddingDp()

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Text(
                            text = stringResource(
                                if (isBlocklist) R.string.vpn_split_blocklist_desc
                                else R.string.vpn_split_whitelist_desc
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.vpn_split_list_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (isBlocklist) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.vpn_split_blocklist_api_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = {
                                    inputText = it
                                    if (errorMessage != null) errorMessage = null
                                },
                                placeholder = {
                                    Text(
                                        text = stringResource(R.string.vpn_split_list_hint),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                isError = errorMessage != null,
                                maxLines = 4,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = { tryAddEntries() },
                                enabled = inputText.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent
                                )
                            ) {
                                Text(
                                    text = stringResource(R.string.vpn_split_add),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (errorMessage != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item {
                    GlassCard {
                        Text(
                            text = stringResource(R.string.vpn_split_entries_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(
                    items = entries,
                    key = { it }
                ) { entry ->
                    val parsedKind = remember(entry) { SplitTunnelRuleValidator.parseSingle(entry)?.kind }
                    val typeLabel = when (parsedKind) {
                        SplitTunnelTargetKind.CIDR_V4,
                        SplitTunnelTargetKind.CIDR_V6 -> stringResource(R.string.vpn_split_type_cidr)
                        SplitTunnelTargetKind.DOMAIN -> stringResource(R.string.vpn_split_type_domain)
                        else -> stringResource(R.string.vpn_split_type_ip)
                    }
                    GlassCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = typeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(colors.accent.copy(alpha = 0.14f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = entry,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { persistEntries(entries.filterNot { it == entry }) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.vpn_split_remove),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
