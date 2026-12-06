package com.sanctum.tower.ui.details

import android.content.Context
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.sanctum.tower.R
import com.sanctum.tower.databinding.ItemDetailComponentBinding
import com.sanctum.tower.databinding.ItemDetailManifestBinding
import com.sanctum.tower.databinding.ItemDetailNativeLibBinding
import com.sanctum.tower.databinding.ItemDetailPermissionBinding
import com.sanctum.tower.databinding.ItemDetailPermissionToggleBinding
import com.sanctum.tower.databinding.ItemDetailPermissionWarningBinding
import com.sanctum.tower.databinding.ItemDetailAppopBinding
import com.sanctum.tower.databinding.ItemDetailRuleEntryBinding
import com.sanctum.tower.databinding.ItemDetailRulesHeaderBinding
import com.sanctum.tower.databinding.ItemDetailScannerSummaryBinding
import com.sanctum.tower.databinding.ItemDetailSectionHeaderBinding
import com.sanctum.tower.databinding.ItemDetailSignatureBinding
import com.sanctum.tower.databinding.ItemDetailSignatureSummaryBinding
import com.sanctum.tower.databinding.ItemDetailTrackerBinding
import com.sanctum.tower.databinding.ItemDetailUsageStatsBinding
import com.sanctum.tower.databinding.ItemDetailUsageStorageBinding
import com.sanctum.tower.permission.AppOpEntry
import com.sanctum.tower.permission.AppOpMode
import com.sanctum.tower.permission.AppOpTimeFormatter
import com.sanctum.tower.permission.AppOpsCompat
import com.sanctum.tower.permission.PrivilegeBackend
import com.sanctum.tower.rules.ComponentRule
import com.sanctum.tower.rules.RulesPrivilege
import com.sanctum.tower.scanner.ApkScanReport
import com.sanctum.tower.scanner.ApkSignatureSchemes
import com.sanctum.tower.scanner.DetectedTracker
import com.sanctum.tower.scanner.NativeLibraryEntry
import com.sanctum.tower.ui.usage.UsageFormatters
import com.sanctum.tower.usage.AppStorageStats
import com.sanctum.tower.usage.PackageUsageInfo
import com.sanctum.tower.usage.TimeInterval
import com.sanctum.tower.utils.HUI

class ComponentAdapter(
    private val onComponentSwitchToggle: (entry: ComponentEntry) -> Unit,
    private val onComponentRowClick: (entry: ComponentEntry) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Warning(val title: String, val message: String) : Row()
        data class EmptyNote(val message: String) : Row()
        data class ComponentRow(
            val entry: ComponentEntry,
            val canModifyType: Boolean,
            val canEdit: Boolean,
            val unavailableReason: String?
        ) : Row()
    }

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                oldItem is Row.Warning && newItem is Row.Warning -> oldItem.title == newItem.title
                oldItem is Row.EmptyNote && newItem is Row.EmptyNote -> true
                oldItem is Row.ComponentRow && newItem is Row.ComponentRow ->
                    oldItem.entry.name == newItem.entry.name && oldItem.entry.type == newItem.entry.type
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    )

    fun submitData(
        context: Context,
        entries: List<ComponentEntry>,
        rulesState: ComponentRulesState,
        query: String = ""
    ) {
        val canModify = !rulesState.isSelfPackage && rulesState.privilege.canModifyComponents
        val trimmed = query.trim()

        val filtered = if (trimmed.isEmpty()) {
            entries
        } else {
            entries.filter { comp ->
                comp.name.contains(trimmed, ignoreCase = true) ||
                    comp.simpleName.contains(trimmed, ignoreCase = true) ||
                    (comp.permission?.contains(trimmed, ignoreCase = true) == true)
            }
        }

        val rows = buildList {
            when {
                rulesState.isSelfPackage -> add(
                    Row.Warning(
                        context.getString(R.string.rule_tier_self_protected),
                        context.getString(R.string.rule_self_protected_banner)
                    )
                )

                !rulesState.privilege.canModifyComponents -> add(
                    Row.Warning(
                        context.getString(R.string.perm_readonly_title),
                        context.getString(R.string.rule_readonly_banner)
                    )
                )
            }

            if (filtered.isEmpty()) {
                val emptyRes = if (trimmed.isEmpty()) R.string.empty_items else R.string.empty_search_results
                add(Row.EmptyNote(context.getString(emptyRes)))
            } else {
                filtered.forEach { comp ->
                    val ruleType = comp.type.toRuleType()
                    val canModifyType = canModify && rulesState.privilege.canModifyType(ruleType)
                    val canEdit = canModifyType && !rulesState.isMutating
                    val unavailableReason = if (canModify && !rulesState.privilege.canModifyType(ruleType)) {
                        context.getString(R.string.rule_requires_root)
                    } else {
                        null
                    }
                    add(
                        Row.ComponentRow(
                            entry = comp,
                            canModifyType = canModifyType,
                            canEdit = canEdit,
                            unavailableReason = unavailableReason
                        )
                    )
                }
            }
        }
        differ.submitList(rows)
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int = when (differ.currentList[position]) {
        is Row.Warning -> TYPE_WARNING
        is Row.EmptyNote -> TYPE_EMPTY
        is Row.ComponentRow -> TYPE_COMPONENT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_WARNING -> WarningHolder(
                ItemDetailPermissionWarningBinding.inflate(inflater, parent, false)
            )
            TYPE_EMPTY -> EmptyHolder(
                ItemDetailSectionHeaderBinding.inflate(inflater, parent, false)
            )
            else -> ComponentHolder(
                ItemDetailComponentBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is Row.Warning -> (holder as WarningHolder).bind(row.title, row.message)
            is Row.EmptyNote -> (holder as EmptyHolder).bind(row.message)
            is Row.ComponentRow -> (holder as ComponentHolder).bind(row)
        }
    }

    private class WarningHolder(private val binding: ItemDetailPermissionWarningBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(title: String, message: String) {
            binding.warningTitle.text = title
            binding.warningMessage.text = message
        }
    }

    private class EmptyHolder(private val binding: ItemDetailSectionHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(message: String) {
            binding.scannerSectionTitle.apply {
                text = message
                setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                setTextColor(context.getColor(R.color.md_theme_onSurfaceVariant))
            }
        }
    }

    private inner class ComponentHolder(private val binding: ItemDetailComponentBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: Row.ComponentRow) {
            val ctx = binding.root.context
            val entry = row.entry
            binding.root.setBackgroundResource(
                if (entry.isTracker) R.drawable.bg_glass_card_tracker else R.drawable.bg_glass_card
            )
            binding.compBadgeTracker.isVisible = entry.isTracker
            binding.compSimpleName.text = entry.simpleName
            binding.compFullName.text = entry.name

            binding.compBadgeExported.apply {
                if (entry.exported) {
                    text = ctx.getString(R.string.label_exported)
                    setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                } else {
                    text = ctx.getString(R.string.label_not_exported)
                    setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                }
            }

            binding.compBadgeEnabled.apply {
                when {
                    entry.isPmDisabled && entry.isIfwBlocked -> {
                        text = ctx.getString(R.string.rule_badge_both_blocked)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isIfwBlocked -> {
                        text = ctx.getString(R.string.rule_badge_ifw_blocked)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isPmDisabled -> {
                        text = ctx.getString(R.string.rule_badge_pm_disabled)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    !entry.enabled -> {
                        text = ctx.getString(R.string.label_disabled)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isForcedEnabled -> {
                        text = ctx.getString(R.string.rule_badge_forced_enabled)
                        setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                    }

                    else -> {
                        text = ctx.getString(R.string.label_enabled)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                    }
                }
            }

            binding.compPermission.apply {
                if (!entry.permission.isNullOrEmpty()) {
                    isVisible = true
                    text = ctx.getString(R.string.label_permission_req, entry.permission)
                } else {
                    isVisible = false
                }
            }

            binding.compUnavailableReason.apply {
                isVisible = !row.unavailableReason.isNullOrEmpty()
                text = row.unavailableReason.orEmpty()
            }

            val isUnblocked = !entry.isBlocked
            binding.compSwitch.apply {
                setOnCheckedChangeListener(null)
                isChecked = isUnblocked
                isEnabled = row.canEdit
                alpha = if (row.canModifyType) 1f else 0.45f
                setOnCheckedChangeListener { _, checked ->
                    if (checked != isUnblocked) {
                        isChecked = isUnblocked
                        if (row.canEdit) {
                            onComponentSwitchToggle(entry)
                        }
                    }
                }
            }

            binding.root.isClickable = row.canEdit
            binding.root.isEnabled = row.canEdit
            binding.root.setOnClickListener(
                if (row.canEdit) {
                    View.OnClickListener { onComponentRowClick(entry) }
                } else {
                    null
                }
            )

            binding.root.setOnLongClickListener {
                HUI.copyText(entry.name)
                HUI.showToast(R.string.msg_text_copied, entry.name)
                true
            }
        }
    }

    companion object {
        private const val TYPE_WARNING = 0
        private const val TYPE_EMPTY = 1
        private const val TYPE_COMPONENT = 2
    }
}

class DeclaredPermissionAdapter :
    ListAdapter<DeclaredPermissionEntry, DeclaredPermissionAdapter.ViewHolder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<DeclaredPermissionEntry>() {
            override fun areItemsTheSame(
                oldItem: DeclaredPermissionEntry,
                newItem: DeclaredPermissionEntry
            ): Boolean = oldItem.name == newItem.name

            override fun areContentsTheSame(
                oldItem: DeclaredPermissionEntry,
                newItem: DeclaredPermissionEntry
            ): Boolean = oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemDetailPermissionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(getItem(position))

    inner class ViewHolder(private val binding: ItemDetailPermissionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: DeclaredPermissionEntry) {
            val ctx = binding.root.context
            binding.permFullName.text = entry.name

            binding.permBadgeScope.apply {
                if (entry.isInternal) {
                    text = ctx.getString(R.string.perm_badge_internal)
                    setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                } else {
                    text = ctx.getString(R.string.perm_badge_external)
                    setTextColor(ctx.getColor(R.color.md_theme_secondary))
                }
            }

            binding.permGroupText.text = ctx.getString(
                R.string.perm_group_format,
                entry.group ?: "null"
            )

            binding.permBadgeProtection.text = entry.protectionLevelString

            binding.permDescription.apply {
                if (!entry.description.isNullOrBlank()) {
                    isVisible = true
                    text = entry.description
                } else {
                    isVisible = false
                }
            }

            binding.root.setOnLongClickListener {
                HUI.copyText(entry.name)
                HUI.showToast(R.string.msg_text_copied, entry.name)
                true
            }
        }
    }
}

class SignatureAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Summary(
            val displayValue: String,
            val isKnown: Boolean,
            val verificationStatus: String? = null
        ) : Row()
        data class EmptyNote(val message: String) : Row()
        data class Cert(val cert: CertificateEntry) : Row()
    }

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                oldItem is Row.Summary && newItem is Row.Summary -> true
                oldItem is Row.EmptyNote && newItem is Row.EmptyNote -> true
                oldItem is Row.Cert && newItem is Row.Cert ->
                    oldItem.cert.sha256 == newItem.cert.sha256 && oldItem.cert.isSourceStamp == newItem.cert.isSourceStamp
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    )

    fun submitData(
        context: Context,
        schemes: ApkSignatureSchemes,
        certificates: List<CertificateEntry>,
        query: String = ""
    ) {
        val trimmed = query.trim()
        val filtered = if (trimmed.isEmpty()) {
            certificates
        } else {
            certificates.filter { cert ->
                cert.algorithm.contains(trimmed, ignoreCase = true) ||
                    cert.subject.contains(trimmed, ignoreCase = true) ||
                    cert.issuer.contains(trimmed, ignoreCase = true) ||
                    cert.serialNumber.contains(trimmed, ignoreCase = true) ||
                    cert.sha256.contains(trimmed, ignoreCase = true) ||
                    cert.sha384.contains(trimmed, ignoreCase = true) ||
                    cert.sha512.contains(trimmed, ignoreCase = true) ||
                    cert.sha1.contains(trimmed, ignoreCase = true) ||
                    cert.md5.contains(trimmed, ignoreCase = true) ||
                    cert.publicKeyAlgorithm.contains(trimmed, ignoreCase = true) ||
                    cert.sigAlgOid.contains(trimmed, ignoreCase = true)
            }
        }

        val unknownText = context.getString(R.string.signatures_schemes_unknown)
        val displayValue = schemes.formatDisplay(unknownText)
        val isKnown = schemes.detectedLabels.isNotEmpty()
        val verificationStatus = when {
            schemes.isSourceStampVerified && schemes.isGooglePlayStamp ->
                context.getString(R.string.signatures_stamp_verified_google_play)
            schemes.isSourceStampVerified ->
                context.getString(R.string.signatures_stamp_verified_generic)
            else -> null
        }

        val rows = buildList {
            add(Row.Summary(displayValue = displayValue, isKnown = isKnown, verificationStatus = verificationStatus))
            if (filtered.isEmpty()) {
                val emptyRes = if (trimmed.isEmpty()) {
                    R.string.signatures_empty_certs
                } else {
                    R.string.empty_search_results
                }
                add(Row.EmptyNote(context.getString(emptyRes)))
            } else {
                filtered.forEach { add(Row.Cert(it)) }
            }
        }
        differ.submitList(rows)
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int = when (differ.currentList[position]) {
        is Row.Summary -> TYPE_SUMMARY
        is Row.EmptyNote -> TYPE_EMPTY
        is Row.Cert -> TYPE_CERT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SUMMARY -> SummaryHolder(
                ItemDetailSignatureSummaryBinding.inflate(inflater, parent, false)
            )
            TYPE_EMPTY -> EmptyHolder(
                ItemDetailSectionHeaderBinding.inflate(inflater, parent, false)
            )
            else -> CertHolder(
                ItemDetailSignatureBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is Row.Summary -> (holder as SummaryHolder).bind(row)
            is Row.EmptyNote -> (holder as EmptyHolder).bind(row.message)
            is Row.Cert -> (holder as CertHolder).bind(row.cert)
        }
    }

    private class SummaryHolder(private val binding: ItemDetailSignatureSummaryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: Row.Summary) {
            val ctx = binding.root.context
            binding.signatureSchemesValue.apply {
                text = row.displayValue
                setTextColor(
                    ctx.getColor(
                        if (row.isKnown) R.color.color_sanctum_halo else R.color.md_theme_onSurfaceVariant
                    )
                )
            }
            binding.signatureVerificationStatus.apply {
                isVisible = !row.verificationStatus.isNullOrBlank()
                text = row.verificationStatus.orEmpty()
            }
            binding.root.setOnClickListener {
                val copyVal = if (!row.verificationStatus.isNullOrBlank()) {
                    "${row.displayValue} — ${row.verificationStatus}"
                } else {
                    row.displayValue
                }
                HUI.copyText(copyVal)
                HUI.showToast(R.string.msg_text_copied, row.displayValue)
            }
        }
    }

    private class EmptyHolder(private val binding: ItemDetailSectionHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(message: String) {
            binding.scannerSectionTitle.apply {
                text = message
                setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                setTextColor(context.getColor(R.color.md_theme_onSurfaceVariant))
            }
        }
    }

    private class CertHolder(private val binding: ItemDetailSignatureBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(cert: CertificateEntry) {
            val ctx = binding.root.context
            binding.certAlgorithm.text = cert.algorithm
            binding.certRoleBadge.apply {
                isVisible = true
                text = if (cert.isSourceStamp) {
                    ctx.getString(R.string.signatures_role_sourcestamp)
                } else {
                    ctx.getString(R.string.signatures_role_signer)
                }
            }
            binding.certVerifiedNote.apply {
                isVisible = cert.isVerified && !cert.verificationNote.isNullOrBlank()
                text = cert.verificationNote.orEmpty()
            }
            binding.certSerial.text = "Serial: ${cert.serialNumber}"
            binding.certSubject.text = "Subject: ${cert.subject}"
            binding.certIssuer.text = "Issuer: ${cert.issuer}"
            binding.certValidity.text = "Valid: ${cert.validFrom}  to  ${cert.validUntil}"

            binding.certMd5.text = cert.md5
            binding.certMd5.setOnClickListener {
                HUI.copyText(cert.md5)
                HUI.showToast(R.string.msg_text_copied, "MD5")
            }

            binding.certSha1.text = cert.sha1
            binding.certSha1.setOnClickListener {
                HUI.copyText(cert.sha1)
                HUI.showToast(R.string.msg_text_copied, "SHA-1")
            }

            binding.certSha256.text = cert.sha256
            binding.certSha256.setOnClickListener {
                HUI.copyText(cert.sha256)
                HUI.showToast(R.string.msg_text_copied, "SHA-256")
            }

            binding.certSha384.text = cert.sha384
            binding.certSha384.setOnClickListener {
                HUI.copyText(cert.sha384)
                HUI.showToast(R.string.msg_text_copied, "SHA-384")
            }

            binding.certSha512.text = cert.sha512
            binding.certSha512.setOnClickListener {
                HUI.copyText(cert.sha512)
                HUI.showToast(R.string.msg_text_copied, "SHA-512")
            }

            val pubMetaParts = buildList {
                if (cert.publicKeyAlgorithm.isNotBlank()) add(cert.publicKeyAlgorithm)
                if (cert.publicKeyFormat.isNotBlank()) add(cert.publicKeyFormat)
                cert.publicKeySizeBits?.let { add("$it-bit") }
                cert.publicKeyExponent?.let { add("Exponent: $it") }
            }
            binding.certPublicKeyMeta.text = pubMetaParts.joinToString(" • ")

            val modulusHex = cert.publicKeyModulusHex
            binding.certPublicKeyModulus.apply {
                if (!modulusHex.isNullOrBlank()) {
                    isVisible = true
                    text = modulusHex
                    setOnClickListener {
                        HUI.copyText(modulusHex)
                        HUI.showToast(R.string.msg_text_copied, "Public Key")
                    }
                } else {
                    isVisible = false
                }
            }

            binding.certSignatureMeta.text = if (cert.sigAlgOid.isNotBlank()) {
                "${cert.algorithm} (OID ${cert.sigAlgOid})"
            } else {
                cert.algorithm
            }
            binding.certSignatureBytes.apply {
                if (cert.signatureHex.isNotBlank()) {
                    isVisible = true
                    text = cert.signatureHex
                    setOnClickListener {
                        HUI.copyText(cert.signatureHex)
                        HUI.showToast(R.string.msg_text_copied, "Signature")
                    }
                } else {
                    isVisible = false
                }
            }

            val ext = cert.extensionsSummary
            binding.certExtensionsLabel.isVisible = !ext.isNullOrBlank()
            binding.certExtensionsValue.apply {
                isVisible = !ext.isNullOrBlank()
                text = ext.orEmpty()
            }
        }
    }

    companion object {
        private const val TYPE_SUMMARY = 0
        private const val TYPE_EMPTY = 1
        private const val TYPE_CERT = 2
    }
}

class ManifestAdapter(
    private val summary: ManifestSummary,
    private val query: String = ""
) : RecyclerView.Adapter<ManifestAdapter.ViewHolder>() {

    override fun getItemCount(): Int = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemDetailManifestBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(summary)

    inner class ViewHolder(private val binding: ItemDetailManifestBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(manifest: ManifestSummary) {
            val trimmed = query.trim()
            binding.manifestStats.text =
                "Activities: ${manifest.activitiesCount}  •  Services: ${manifest.servicesCount}\nReceivers: ${manifest.receiversCount}  •  Providers: ${manifest.providersCount}\nPermissions: ${manifest.permissionsCount}"

            binding.manifestSharedUid.text =
                if (manifest.sharedUserId != null) "Shared User ID: ${manifest.sharedUserId}"
                else "Shared User ID: None"

            val filteredMeta = if (trimmed.isEmpty()) {
                manifest.metaData
            } else {
                manifest.metaData.filter { (k, v) ->
                    k.contains(trimmed, ignoreCase = true) || v.contains(trimmed, ignoreCase = true)
                }
            }

            if (filteredMeta.isNotEmpty()) {
                val metaStr = filteredMeta.joinToString("\n") { (k, v) -> "• $k = $v" }
                binding.manifestMetadata.text = "Meta-data (${filteredMeta.size}):\n$metaStr"
                binding.manifestMetadata.isVisible = true
            } else {
                binding.manifestMetadata.isVisible = false
            }

            val rawText = if (manifest.rawXml.isNullOrEmpty()) {
                null
            } else if (trimmed.isEmpty()) {
                manifest.rawXml
            } else {
                manifest.rawXml.lineSequence()
                    .filter { it.contains(trimmed, ignoreCase = true) }
                    .joinToString("\n")
                    .ifEmpty { null }
            }

            if (!rawText.isNullOrEmpty()) {
                binding.rawManifestCard.isVisible = true
                binding.rawManifestText.text = rawText
                binding.btnCopyManifest.setOnClickListener {
                    HUI.copyText(rawText)
                    HUI.showToast(R.string.msg_copied)
                }
            } else {
                binding.rawManifestCard.isVisible = false
            }
        }
    }
}

class TrackersLibrariesAdapter(
    context: Context,
    report: ApkScanReport,
    query: String = ""
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Summary(val report: ApkScanReport) : Row()
        data class Header(val title: String) : Row()
        data class EmptyNote(val message: String) : Row()
        data class TrackerRow(val tracker: DetectedTracker) : Row()
        data class NativeLibRow(val lib: NativeLibraryEntry) : Row()
    }

    private val rows: List<Row> = buildList {
        val trimmed = query.trim()
        val filteredTrackers = if (trimmed.isEmpty()) {
            report.trackers
        } else {
            report.trackers.filter { t ->
                t.name.contains(trimmed, ignoreCase = true) ||
                    t.category.contains(trimmed, ignoreCase = true) ||
                    t.matchedSignatures.any { it.contains(trimmed, ignoreCase = true) } ||
                    t.matchedComponents.any { it.contains(trimmed, ignoreCase = true) }
            }
        }
        val filteredLibs = if (trimmed.isEmpty()) {
            report.nativeLibraries
        } else {
            report.nativeLibraries.filter { lib ->
                lib.fileName.contains(trimmed, ignoreCase = true) ||
                    lib.abi.contains(trimmed, ignoreCase = true) ||
                    lib.sourceApk.contains(trimmed, ignoreCase = true)
            }
        }

        add(Row.Summary(report))
        add(Row.Header(context.getString(R.string.scanner_trackers_section, filteredTrackers.size)))
        if (filteredTrackers.isEmpty()) {
            val emptyRes = if (trimmed.isEmpty()) R.string.scanner_no_trackers else R.string.empty_search_results
            add(Row.EmptyNote(context.getString(emptyRes)))
        } else {
            filteredTrackers.forEach { add(Row.TrackerRow(it)) }
        }
        add(Row.Header(context.getString(R.string.scanner_libs_section, filteredLibs.size)))
        if (filteredLibs.isEmpty()) {
            val emptyRes = if (trimmed.isEmpty()) R.string.scanner_no_libs else R.string.empty_search_results
            add(Row.EmptyNote(context.getString(emptyRes)))
        } else {
            filteredLibs.forEach { add(Row.NativeLibRow(it)) }
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.Summary -> TYPE_SUMMARY
        is Row.Header, is Row.EmptyNote -> TYPE_HEADER
        is Row.TrackerRow -> TYPE_TRACKER
        is Row.NativeLibRow -> TYPE_NATIVE_LIB
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SUMMARY -> SummaryHolder(
                ItemDetailScannerSummaryBinding.inflate(inflater, parent, false)
            )
            TYPE_HEADER -> HeaderHolder(
                ItemDetailSectionHeaderBinding.inflate(inflater, parent, false)
            )
            TYPE_TRACKER -> TrackerHolder(
                ItemDetailTrackerBinding.inflate(inflater, parent, false)
            )
            else -> NativeLibHolder(
                ItemDetailNativeLibBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Summary -> (holder as SummaryHolder).bind(row.report)
            is Row.Header -> (holder as HeaderHolder).bind(row.title, isEmptyNote = false)
            is Row.EmptyNote -> (holder as HeaderHolder).bind(row.message, isEmptyNote = true)
            is Row.TrackerRow -> (holder as TrackerHolder).bind(row.tracker)
            is Row.NativeLibRow -> (holder as NativeLibHolder).bind(row.lib)
        }
    }

    private class SummaryHolder(private val binding: ItemDetailScannerSummaryBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(report: ApkScanReport) {
            val ctx = binding.root.context
            val abiText = if (report.architectures.isEmpty()) {
                ctx.getString(R.string.scanner_abi_none)
            } else {
                report.architectures.joinToString(", ")
            }
            binding.scannerSummaryStats.text = ctx.getString(
                R.string.scanner_stats_format,
                report.trackers.size,
                report.nativeLibraries.size,
                abiText,
                report.apksScanned,
                report.dexFilesScanned
            )
            binding.scannerTruncatedNotice.isVisible = report.truncatedByLimit
        }
    }

    private class HeaderHolder(private val binding: ItemDetailSectionHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(text: String, isEmptyNote: Boolean) {
            val view = binding.scannerSectionTitle
            view.text = text
            if (isEmptyNote) {
                view.setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                view.setTextColor(view.context.getColor(R.color.md_theme_onSurfaceVariant))
            } else {
                view.setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                view.setTextColor(view.context.getColor(R.color.color_sanctum_halo))
            }
        }
    }

    private class TrackerHolder(private val binding: ItemDetailTrackerBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(tracker: DetectedTracker) {
            binding.trackerName.text = tracker.name
            binding.trackerCategory.text = tracker.category
            val detailText = buildString {
                if (tracker.matchedComponents.isNotEmpty()) {
                    append("Components (${tracker.matchedComponents.size}):\n")
                    append(tracker.matchedComponents.joinToString("\n") { "• $it" })
                }
                if (tracker.matchedSignatures.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append("Signatures: ${tracker.matchedSignatures.joinToString(", ")}")
                }
            }
            binding.trackerSignature.text = detailText.ifEmpty { tracker.matchedSignature }
            binding.root.setOnLongClickListener {
                val copyVal = detailText.ifEmpty { tracker.matchedSignature }
                HUI.copyText(copyVal)
                HUI.showToast(R.string.msg_text_copied, tracker.name)
                true
            }
        }
    }

    private class NativeLibHolder(private val binding: ItemDetailNativeLibBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(lib: NativeLibraryEntry) {
            val ctx = binding.root.context
            binding.nativeLibName.text = lib.fileName
            binding.nativeLibAbi.text = lib.abi
            val sizeStr = Formatter.formatShortFileSize(ctx, lib.sizeBytes)
            binding.nativeLibMeta.text = "$sizeStr  •  ${lib.sourceApk}"
            binding.root.setOnLongClickListener {
                HUI.copyText(lib.fileName)
                HUI.showToast(R.string.msg_text_copied, lib.fileName)
                true
            }
        }
    }

    companion object {
        private const val TYPE_SUMMARY = 0
        private const val TYPE_HEADER = 1
        private const val TYPE_TRACKER = 2
        private const val TYPE_NATIVE_LIB = 3
    }
}

class UsesPermissionsAdapter(
    private val onPermissionToggleRequested: (entry: PermissionEntry, currentAllowed: Boolean) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Warning(val title: String, val message: String) : Row()
        data class EmptyNote(val message: String) : Row()
        data class PermissionRow(
            val entry: PermissionEntry,
            val isAllowed: Boolean,
            val flagsText: String,
            val toggleable: Boolean
        ) : Row()
    }

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                oldItem is Row.Warning && newItem is Row.Warning -> oldItem.title == newItem.title
                oldItem is Row.EmptyNote && newItem is Row.EmptyNote -> true
                oldItem is Row.PermissionRow && newItem is Row.PermissionRow ->
                    oldItem.entry.name == newItem.entry.name
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    )

    fun submitData(
        context: Context,
        permissions: List<PermissionEntry>,
        state: PermissionOpsState?,
        query: String = ""
    ) {
        val ready = state as? PermissionOpsState.Ready
        val privilege = ready?.privilege
        val isMutating = ready?.isMutating == true
        val appOpsByCode = ready?.appOps?.associateBy { it.opCode }.orEmpty()

        val trimmed = query.trim()
        val filtered = if (trimmed.isEmpty()) {
            permissions
        } else {
            permissions.filter { p ->
                p.name.contains(trimmed, ignoreCase = true) ||
                    p.simpleName.contains(trimmed, ignoreCase = true) ||
                    p.description.contains(trimmed, ignoreCase = true) ||
                    p.protectionLevelString.contains(trimmed, ignoreCase = true) ||
                    (p.definingPackage?.contains(trimmed, ignoreCase = true) == true)
            }
        }

        val prepared = filtered.map { entry ->
            val opEntry = if (entry.isAppOpBacked) {
                appOpsByCode[entry.appOpCode]
                    ?: AppOpsCompat.opToSwitch(entry.appOpCode)
                        .takeIf { it >= 0 }
                        ?.let { appOpsByCode[it] }
            } else {
                null
            }

            val isAllowed = when {
                entry.isAppOpBacked && opEntry != null -> when (opEntry.mode) {
                    AppOpMode.ALLOWED -> true
                    AppOpMode.IGNORED, AppOpMode.ERRORED -> false
                    AppOpMode.DEFAULT -> {
                        if (entry.isRuntime) entry.isGranted
                        else AppOpsCompat.isOpDefaultAllowed(opEntry.opCode)
                    }
                }

                entry.isAppOpBacked -> {
                    entry.isGranted || AppOpsCompat.isOpDefaultAllowed(entry.appOpCode)
                }

                else -> entry.isGranted
            }

            val canWork = !isMutating && privilege != null && (
                (entry.isAppOpBacked && privilege.canToggleAppOps) ||
                    (entry.isRuntime && privilege.canTogglePermissions)
                )

            val flagsText = when {
                entry.isAppOpBacked && opEntry != null && !entry.isRuntime -> {
                    val baseTokens = entry.protectionLevelString.substringBeforeLast('|')
                    "$baseTokens|op:${opEntry.mode.rawLabel}"
                }

                entry.isAppOpBacked && opEntry != null && opEntry.mode != AppOpMode.DEFAULT -> {
                    "${entry.protectionLevelString}|op:${opEntry.mode.rawLabel}"
                }

                else -> entry.protectionLevelString
            }

            Row.PermissionRow(
                entry = entry,
                isAllowed = isAllowed,
                flagsText = flagsText,
                toggleable = canWork
            )
        }.sortedWith(
            compareByDescending<Row.PermissionRow> { it.entry.isRuntime || it.entry.isAppOpBacked }
                .thenBy { it.entry.simpleName.lowercase(java.util.Locale.ROOT) }
                .thenBy { it.entry.name }
        )

        val rows = buildList {
            if (privilege != null && (!privilege.canTogglePermissions || !privilege.canToggleAppOps)) {
                val (title, message) = when {
                    !privilege.canTogglePermissions && !privilege.canToggleAppOps -> {
                        context.getString(R.string.perm_readonly_title) to
                            context.getString(R.string.perm_uses_readonly_banner)
                    }

                    privilege.backend == PrivilegeBackend.DEVICE_OWNER -> {
                        context.getString(R.string.perm_owner_banner_title) to
                            context.getString(R.string.perm_owner_banner)
                    }

                    else -> {
                        context.getString(R.string.perm_privapp_banner_title) to
                            context.getString(R.string.perm_privapp_banner)
                    }
                }
                add(Row.Warning(title, message))
            }
            if (prepared.isEmpty()) {
                val emptyRes = if (trimmed.isEmpty()) R.string.perm_empty_permissions else R.string.empty_search_results
                add(Row.EmptyNote(context.getString(emptyRes)))
            } else {
                addAll(prepared)
            }
        }
        differ.submitList(rows)
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int = when (differ.currentList[position]) {
        is Row.Warning -> TYPE_WARNING
        is Row.EmptyNote -> TYPE_EMPTY
        is Row.PermissionRow -> TYPE_PERMISSION
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_WARNING -> WarningHolder(
                ItemDetailPermissionWarningBinding.inflate(inflater, parent, false)
            )
            TYPE_EMPTY -> EmptyHolder(
                ItemDetailSectionHeaderBinding.inflate(inflater, parent, false)
            )
            else -> PermissionToggleHolder(
                ItemDetailPermissionToggleBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is Row.Warning -> (holder as WarningHolder).bind(row.title, row.message)
            is Row.EmptyNote -> (holder as EmptyHolder).bind(row.message)
            is Row.PermissionRow -> (holder as PermissionToggleHolder).bind(row)
        }
    }

    private class WarningHolder(private val binding: ItemDetailPermissionWarningBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(title: String, message: String) {
            binding.warningTitle.text = title
            binding.warningMessage.text = message
        }
    }

    private class EmptyHolder(private val binding: ItemDetailSectionHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(message: String) {
            binding.scannerSectionTitle.apply {
                text = message
                setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                setTextColor(context.getColor(R.color.md_theme_onSurfaceVariant))
            }
        }
    }

    private inner class PermissionToggleHolder(private val binding: ItemDetailPermissionToggleBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row.PermissionRow) {
            val ctx = binding.root.context
            val entry = row.entry
            binding.root.setBackgroundResource(
                if (entry.isDangerous) R.drawable.bg_glass_card_danger else R.drawable.bg_glass_card
            )
            binding.permToggleFullName.text = entry.name
            binding.permToggleDescription.text = entry.description

            binding.permToggleFlagsBadge.apply {
                text = "⚑ ${row.flagsText}"
                setTextColor(
                    if (entry.isDangerous) MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError)
                    else if (row.isAllowed) ctx.getColor(R.color.color_sanctum_halo)
                    else ctx.getColor(R.color.md_theme_onSurfaceVariant)
                )
            }

            binding.permTogglePackage.text = ctx.getString(
                R.string.perm_defining_package_format,
                entry.definingPackage ?: "unknown"
            )

            val toggleable = row.toggleable
            binding.permToggleSwitch.apply {
                setOnCheckedChangeListener(null)
                isChecked = row.isAllowed
                isEnabled = toggleable
                alpha = if (toggleable) 1f else 0.45f
                setOnClickListener {
                    isChecked = row.isAllowed
                    if (toggleable) {
                        onPermissionToggleRequested(entry, row.isAllowed)
                    }
                }
            }

            binding.root.setOnClickListener(
                if (toggleable) {
                    View.OnClickListener {
                        onPermissionToggleRequested(entry, row.isAllowed)
                    }
                } else {
                    null
                }
            )
            binding.root.isClickable = toggleable

            binding.root.setOnLongClickListener {
                HUI.copyText(entry.name)
                HUI.showToast(R.string.msg_text_copied, entry.name)
                true
            }
        }
    }

    companion object {
        private const val TYPE_WARNING = 0
        private const val TYPE_EMPTY = 1
        private const val TYPE_PERMISSION = 2
    }
}

class AppOpsAdapter(
    private val onAppOpSwitchToggle: (entry: AppOpEntry, targetMode: AppOpMode) -> Unit,
    private val onAppOpRowClick: (entry: AppOpEntry) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Warning(val title: String, val message: String) : Row()
        data class EmptyNote(val message: String) : Row()
        data class AppOpRow(
            val entry: AppOpEntry,
            val canToggleAppOps: Boolean,
            val canEdit: Boolean
        ) : Row()
    }

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                oldItem is Row.Warning && newItem is Row.Warning -> oldItem.title == newItem.title
                oldItem is Row.EmptyNote && newItem is Row.EmptyNote -> true
                oldItem is Row.AppOpRow && newItem is Row.AppOpRow ->
                    oldItem.entry.opCode == newItem.entry.opCode
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    )

    fun submitData(
        context: Context,
        state: PermissionOpsState.Ready,
        query: String = ""
    ) {
        val privilege = state.privilege
        val canToggle = privilege.canToggleAppOps
        val canEdit = canToggle && !state.isMutating

        val trimmed = query.trim()
        val filtered = if (trimmed.isEmpty()) {
            state.appOps
        } else {
            state.appOps.filter { entry ->
                entry.opCode.toString().contains(trimmed, ignoreCase = true) ||
                    entry.cliName.contains(trimmed, ignoreCase = true) ||
                    entry.opName.contains(trimmed, ignoreCase = true) ||
                    entry.description.contains(trimmed, ignoreCase = true) ||
                    entry.mode.rawLabel.contains(trimmed, ignoreCase = true) ||
                    entry.mode.getLabel(context).contains(trimmed, ignoreCase = true) ||
                    (entry.permissionName?.contains(trimmed, ignoreCase = true) == true) ||
                    (entry.definingPackage?.contains(trimmed, ignoreCase = true) == true) ||
                    (entry.permissionGroup?.contains(trimmed, ignoreCase = true) == true) ||
                    (entry.switchOpCliName?.contains(trimmed, ignoreCase = true) == true)
            }
        }

        val rows = buildList {
            if (!canToggle) {
                val (title, message) = if (privilege.backend == PrivilegeBackend.DEVICE_OWNER) {
                    context.getString(R.string.perm_owner_banner_title) to
                        context.getString(R.string.perm_owner_banner)
                } else {
                    context.getString(R.string.perm_readonly_title) to
                        context.getString(R.string.perm_appops_readonly_banner)
                }
                add(Row.Warning(title, message))
            }

            if (filtered.isEmpty()) {
                val emptyRes = if (trimmed.isEmpty()) R.string.perm_empty_appops else R.string.empty_search_results
                add(Row.EmptyNote(context.getString(emptyRes)))
            } else {
                filtered.forEach { add(Row.AppOpRow(it, canToggleAppOps = canToggle, canEdit = canEdit)) }
            }
        }
        differ.submitList(rows)
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int = when (differ.currentList[position]) {
        is Row.Warning -> TYPE_WARNING
        is Row.EmptyNote -> TYPE_EMPTY
        is Row.AppOpRow -> TYPE_APPOP
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_WARNING -> WarningHolder(
                ItemDetailPermissionWarningBinding.inflate(inflater, parent, false)
            )
            TYPE_EMPTY -> EmptyHolder(
                ItemDetailSectionHeaderBinding.inflate(inflater, parent, false)
            )
            else -> AppOpHolder(
                ItemDetailAppopBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is Row.Warning -> (holder as WarningHolder).bind(row.title, row.message)
            is Row.EmptyNote -> (holder as EmptyHolder).bind(row.message)
            is Row.AppOpRow -> (holder as AppOpHolder).bind(row)
        }
    }

    private class WarningHolder(private val binding: ItemDetailPermissionWarningBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(title: String, message: String) {
            binding.warningTitle.text = title
            binding.warningMessage.text = message
        }
    }

    private class EmptyHolder(private val binding: ItemDetailSectionHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(message: String) {
            binding.scannerSectionTitle.apply {
                text = message
                setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                setTextColor(context.getColor(R.color.md_theme_onSurfaceVariant))
            }
        }
    }

    private inner class AppOpHolder(private val binding: ItemDetailAppopBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row.AppOpRow) {
            val ctx = binding.root.context
            val entry = row.entry
            val canToggleAppOps = row.canToggleAppOps
            val canEdit = row.canEdit

            binding.root.setBackgroundResource(
                if (entry.isDangerous) R.drawable.bg_glass_card_danger else R.drawable.bg_glass_card
            )
            binding.appopNumber.text = entry.opCode.toString()
            binding.appopTitle.text = entry.cliName
            binding.appopDescription.text = entry.description

            binding.appopFlags.apply {
                val flags = entry.protectionLevelString
                if (!flags.isNullOrBlank()) {
                    isVisible = true
                    text = "⚑ $flags"
                    setTextColor(
                        if (entry.isDangerous) MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError)
                        else ctx.getColor(R.color.md_theme_onSurfaceVariant)
                    )
                } else {
                    isVisible = false
                }
            }

            binding.appopPermission.apply {
                val perm = entry.permissionName
                if (!perm.isNullOrBlank()) {
                    isVisible = true
                    text = ctx.getString(R.string.appop_permission_format, perm)
                } else {
                    isVisible = false
                }
            }

            binding.appopPackage.apply {
                val pkg = entry.definingPackage
                if (!pkg.isNullOrBlank()) {
                    isVisible = true
                    text = ctx.getString(R.string.appop_package_format, pkg)
                } else {
                    isVisible = false
                }
            }

            binding.appopGroup.apply {
                val group = entry.permissionGroup
                if (!group.isNullOrBlank()) {
                    isVisible = true
                    text = ctx.getString(R.string.appop_group_format, group)
                } else {
                    isVisible = false
                }
            }

            val metaParts = mutableListOf(
                ctx.getString(R.string.appop_meta_mode, entry.mode.rawLabel)
            )
            if (!entry.switchOpCliName.isNullOrBlank()) {
                metaParts += ctx.getString(R.string.appop_meta_controlled_by, entry.switchOpCliName)
            }
            AppOpTimeFormatter.formatDuration(ctx, entry.durationMs, entry.isRunning)?.let { dur ->
                metaParts += ctx.getString(R.string.appop_meta_duration, dur)
            }
            AppOpTimeFormatter.formatAcceptTime(ctx, entry.acceptTimeMs)?.let { acc ->
                metaParts += ctx.getString(R.string.appop_meta_accept_time, acc)
            }
            binding.appopMeta.text = metaParts.joinToString(", ")

            val isAllowed = entry.mode == AppOpMode.ALLOWED ||
                (entry.mode == AppOpMode.DEFAULT &&
                    AppOpsCompat.isOpDefaultAllowed(entry.switchOpCode ?: entry.opCode))

            binding.appopSwitch.apply {
                setOnCheckedChangeListener(null)
                isChecked = isAllowed
                isEnabled = canEdit
                alpha = if (canToggleAppOps) 1f else 0.45f
                setOnClickListener {
                    isChecked = isAllowed
                    if (canEdit) {
                        val targetMode = if (isAllowed) AppOpMode.IGNORED else AppOpMode.ALLOWED
                        onAppOpSwitchToggle(entry, targetMode)
                    }
                }
            }

            binding.appopModeBadge.apply {
                text = entry.mode.getLabel(ctx)
                alpha = if (canToggleAppOps) 1f else 0.55f
                when (entry.mode) {
                    AppOpMode.ALLOWED -> setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                    AppOpMode.IGNORED, AppOpMode.ERRORED -> setTextColor(
                        MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError)
                    )
                    AppOpMode.DEFAULT -> setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                }
            }

            binding.root.isClickable = canEdit
            binding.root.isEnabled = canEdit
            binding.root.setOnClickListener(
                if (canEdit) {
                    View.OnClickListener { onAppOpRowClick(entry) }
                } else {
                    null
                }
            )

            binding.root.setOnLongClickListener {
                val copyValue = "#${entry.opCode} ${entry.cliName} (${entry.opName})"
                HUI.copyText(copyValue)
                HUI.showToast(R.string.msg_text_copied, copyValue)
                true
            }
        }
    }

    companion object {
        private const val TYPE_WARNING = 0
        private const val TYPE_EMPTY = 1
        private const val TYPE_APPOP = 2
    }
}

class AppRulesAdapter(
    private val onResetAllClick: () -> Unit,
    private val onReapplyClick: () -> Unit,
    private val onRuleSwitchToggle: (entry: ComponentRuleEntry) -> Unit,
    private val onRuleRowClick: (entry: ComponentRuleEntry) -> Unit,
    private val onRuleDeleteClick: (entry: ComponentRuleEntry) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Header(
            val totalCount: Int,
            val ifwCount: Int,
            val pmCount: Int,
            val privilege: RulesPrivilege,
            val isSelfPackage: Boolean,
            val isMutating: Boolean
        ) : Row()

        data class Warning(val title: String, val message: String) : Row()
        data class EmptyNote(val message: String) : Row()
        data class RuleRow(
            val entry: ComponentRuleEntry,
            val canModifyType: Boolean,
            val canEdit: Boolean,
            val canDelete: Boolean,
            val unavailableReason: String?
        ) : Row()
    }

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                oldItem is Row.Header && newItem is Row.Header -> true
                oldItem is Row.Warning && newItem is Row.Warning -> oldItem.title == newItem.title
                oldItem is Row.EmptyNote && newItem is Row.EmptyNote -> true
                oldItem is Row.RuleRow && newItem is Row.RuleRow ->
                    oldItem.entry.componentName == newItem.entry.componentName &&
                        oldItem.entry.type == newItem.entry.type
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    )

    fun submitData(
        context: Context,
        rulesState: ComponentRulesState,
        query: String = ""
    ) {
        val canModify = !rulesState.isSelfPackage && rulesState.privilege.canModifyComponents
        val canDelete = !rulesState.isSelfPackage && !rulesState.isMutating
        val trimmed = query.trim()

        val allRules = rulesState.rules
        val filtered = if (trimmed.isEmpty()) {
            allRules
        } else {
            allRules.filter { rule ->
                rule.componentName.contains(trimmed, ignoreCase = true) ||
                    rule.simpleName.contains(trimmed, ignoreCase = true) ||
                    rule.type.name.contains(trimmed, ignoreCase = true)
            }
        }

        val ifwCount = allRules.count { it.isIfw }
        val pmCount = allRules.count { it.isPmDisabled || it.isEnabledOverride }

        val rows = buildList {
            add(
                Row.Header(
                    totalCount = allRules.size,
                    ifwCount = ifwCount,
                    pmCount = pmCount,
                    privilege = rulesState.privilege,
                    isSelfPackage = rulesState.isSelfPackage,
                    isMutating = rulesState.isMutating
                )
            )
            when {
                rulesState.isSelfPackage -> add(
                    Row.Warning(
                        context.getString(R.string.rule_tier_self_protected),
                        context.getString(R.string.rule_self_protected_banner)
                    )
                )

                !rulesState.privilege.canModifyComponents -> add(
                    Row.Warning(
                        context.getString(R.string.perm_readonly_title),
                        context.getString(R.string.rule_readonly_banner)
                    )
                )
            }

            if (filtered.isEmpty()) {
                val emptyRes = if (trimmed.isEmpty()) R.string.rule_empty_app else R.string.empty_search_results
                add(Row.EmptyNote(context.getString(emptyRes)))
            } else {
                filtered.forEach { entry ->
                    val canModifyType = canModify && rulesState.privilege.canModifyType(entry.type)
                    val canEdit = canModifyType && !rulesState.isMutating
                    val unavailableReason = if (canModify && !rulesState.privilege.canModifyType(entry.type)) {
                        context.getString(R.string.rule_requires_root)
                    } else {
                        null
                    }
                    add(
                        Row.RuleRow(
                            entry = entry,
                            canModifyType = canModifyType,
                            canEdit = canEdit,
                            canDelete = canDelete,
                            unavailableReason = unavailableReason
                        )
                    )
                }
            }
        }
        differ.submitList(rows)
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int = when (differ.currentList[position]) {
        is Row.Header -> TYPE_HEADER
        is Row.Warning -> TYPE_WARNING
        is Row.EmptyNote -> TYPE_EMPTY
        is Row.RuleRow -> TYPE_RULE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(
                ItemDetailRulesHeaderBinding.inflate(inflater, parent, false)
            )
            TYPE_WARNING -> WarningHolder(
                ItemDetailPermissionWarningBinding.inflate(inflater, parent, false)
            )
            TYPE_EMPTY -> EmptyHolder(
                ItemDetailSectionHeaderBinding.inflate(inflater, parent, false)
            )
            else -> RuleHolder(
                ItemDetailRuleEntryBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is Row.Header -> (holder as HeaderHolder).bind(row)
            is Row.Warning -> (holder as WarningHolder).bind(row.title, row.message)
            is Row.EmptyNote -> (holder as EmptyHolder).bind(row.message)
            is Row.RuleRow -> (holder as RuleHolder).bind(row)
        }
    }

    private inner class HeaderHolder(private val binding: ItemDetailRulesHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row.Header) {
            val ctx = binding.root.context
            val tierLabel = when {
                row.isSelfPackage -> ctx.getString(R.string.rule_tier_self_protected)
                row.privilege.canUseIfw -> ctx.getString(R.string.rule_tier_root_ifw)
                row.privilege.canUsePm -> ctx.getString(R.string.rule_tier_pm_only)
                else -> ctx.getString(R.string.rule_tier_readonly)
            }
            binding.rulesHeaderSummary.text = ctx.getString(
                R.string.rule_app_header_summary,
                row.totalCount,
                row.ifwCount,
                row.pmCount,
                tierLabel
            )
            val canAct = !row.isSelfPackage && row.privilege.canModifyComponents && !row.isMutating
            binding.btnRulesResetAll.isEnabled = canAct
            binding.btnRulesResetAll.alpha = if (canAct) 1f else 0.45f
            binding.btnRulesResetAll.setOnClickListener {
                if (canAct) onResetAllClick()
            }
            val canReapply = canAct && row.totalCount > 0
            binding.btnRulesReapply.isEnabled = canReapply
            binding.btnRulesReapply.alpha = if (canReapply) 1f else 0.45f
            binding.btnRulesReapply.setOnClickListener {
                if (canReapply) onReapplyClick()
            }
        }
    }

    private class WarningHolder(private val binding: ItemDetailPermissionWarningBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(title: String, message: String) {
            binding.warningTitle.text = title
            binding.warningMessage.text = message
        }
    }

    private class EmptyHolder(private val binding: ItemDetailSectionHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(message: String) {
            binding.scannerSectionTitle.apply {
                text = message
                setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                setTextColor(context.getColor(R.color.md_theme_onSurfaceVariant))
            }
        }
    }

    private inner class RuleHolder(private val binding: ItemDetailRuleEntryBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row.RuleRow) {
            val ctx = binding.root.context
            val entry = row.entry
            binding.ruleSimpleName.text = entry.simpleName
            binding.ruleFullName.text = entry.componentName

            binding.ruleTypeBadge.text = when (entry.type) {
                ComponentRule.Type.ACTIVITY -> ctx.getString(R.string.rule_type_activity)
                ComponentRule.Type.RECEIVER -> ctx.getString(R.string.rule_type_receiver)
                ComponentRule.Type.SERVICE -> ctx.getString(R.string.rule_type_service)
                ComponentRule.Type.PROVIDER -> ctx.getString(R.string.rule_type_provider)
            }

            binding.ruleStatusBadge.apply {
                when {
                    entry.isIfw -> {
                        text = ctx.getString(R.string.rule_badge_ifw_blocked)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isPmDisabled -> {
                        text = ctx.getString(R.string.rule_badge_pm_disabled)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isEnabledOverride -> {
                        text = ctx.getString(R.string.rule_badge_forced_enabled)
                        setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                    }

                    else -> {
                        text = ctx.getString(R.string.label_enabled)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                    }
                }
            }

            binding.ruleUnavailableReason.apply {
                isVisible = !row.unavailableReason.isNullOrEmpty()
                text = row.unavailableReason.orEmpty()
            }

            val isUnblocked = !entry.isBlocked
            binding.ruleSwitch.apply {
                setOnCheckedChangeListener(null)
                isChecked = isUnblocked
                isEnabled = row.canEdit
                alpha = if (row.canModifyType) 1f else 0.45f
                setOnCheckedChangeListener { _, checked ->
                    if (checked != isUnblocked) {
                        isChecked = isUnblocked
                        if (row.canEdit) {
                            onRuleSwitchToggle(entry)
                        }
                    }
                }
            }

            binding.btnRuleDelete.apply {
                isEnabled = row.canDelete
                alpha = if (row.canDelete) 1f else 0.45f
                setOnClickListener {
                    if (row.canDelete) {
                        onRuleDeleteClick(entry)
                    }
                }
            }

            binding.root.isClickable = row.canEdit
            binding.root.isEnabled = row.canEdit
            binding.root.setOnClickListener(
                if (row.canEdit) {
                    View.OnClickListener { onRuleRowClick(entry) }
                } else {
                    null
                }
            )

            binding.root.setOnLongClickListener {
                HUI.copyText(entry.componentName)
                HUI.showToast(R.string.msg_text_copied, entry.componentName)
                true
            }
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_WARNING = 1
        private const val TYPE_EMPTY = 2
        private const val TYPE_RULE = 3
    }
}

class AppUsageAdapter(
    private val onIntervalSelected: (TimeInterval.IntervalType) -> Unit,
    private val onGrantAccessClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class StorageRow(val storage: AppStorageStats) : Row()
        data class UsageStatsRow(
            val intervalType: TimeInterval.IntervalType,
            val hasUsageAccess: Boolean,
            val info: PackageUsageInfo
        ) : Row()
    }

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                oldItem is Row.StorageRow && newItem is Row.StorageRow -> true
                oldItem is Row.UsageStatsRow && newItem is Row.UsageStatsRow -> true
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    )

    fun submitData(state: AppUsageState.Ready) {
        val storage = state.info.storageStats ?: AppStorageStats(0L, 0L, 0L, 0L, false)
        differ.submitList(
            listOf(
                Row.StorageRow(storage),
                Row.UsageStatsRow(
                    intervalType = state.intervalType,
                    hasUsageAccess = state.hasUsageAccess,
                    info = state.info
                )
            )
        )
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int = when (differ.currentList[position]) {
        is Row.StorageRow -> TYPE_STORAGE
        is Row.UsageStatsRow -> TYPE_USAGE_STATS
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_STORAGE -> StorageHolder(
                ItemDetailUsageStorageBinding.inflate(inflater, parent, false)
            )
            else -> UsageStatsHolder(
                ItemDetailUsageStatsBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is Row.StorageRow -> (holder as StorageHolder).bind(row.storage)
            is Row.UsageStatsRow -> (holder as UsageStatsHolder).bind(row)
        }
    }

    private class StorageHolder(private val binding: ItemDetailUsageStorageBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(storage: AppStorageStats) {
            val ctx = binding.root.context
            val total = storage.totalBytes
            binding.usageStorageTotal.text = ctx.getString(
                R.string.usage_storage_total,
                Formatter.formatShortFileSize(ctx, total)
            )
            binding.usageApkSize.text = Formatter.formatShortFileSize(ctx, storage.apkSizeBytes)
            binding.usageDataSize.text = Formatter.formatShortFileSize(ctx, storage.dataSizeBytes)
            binding.usageCacheSize.text = Formatter.formatShortFileSize(ctx, storage.cacheSizeBytes)
            binding.usageStorageApproxNote.isVisible = storage.isApproximate

            if (total > 0L) {
                val totalD = total.toDouble()
                setSegmentWeight(binding.usageBarApk, (storage.apkSizeBytes / totalD).toFloat(), storage.apkSizeBytes > 0L)
                setSegmentWeight(binding.usageBarData, (storage.dataSizeBytes / totalD).toFloat(), storage.dataSizeBytes > 0L)
                setSegmentWeight(binding.usageBarCache, (storage.cacheSizeBytes / totalD).toFloat(), storage.cacheSizeBytes > 0L)
                setSegmentWeight(binding.usageBarEmpty, 0f, false)
            } else {
                setSegmentWeight(binding.usageBarApk, 0f, false)
                setSegmentWeight(binding.usageBarData, 0f, false)
                setSegmentWeight(binding.usageBarCache, 0f, false)
                setSegmentWeight(binding.usageBarEmpty, 1f, true)
            }
        }

        private fun setSegmentWeight(view: View, weight: Float, visible: Boolean) {
            val lp = view.layoutParams as? LinearLayout.LayoutParams
            if (lp != null && lp.weight != weight) {
                lp.weight = weight
                view.layoutParams = lp
            }
            view.isVisible = visible
        }
    }

    private inner class UsageStatsHolder(private val binding: ItemDetailUsageStatsBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: Row.UsageStatsRow) {
            val ctx = binding.root.context

            binding.usageIntervalChips.setOnCheckedStateChangeListener(null)
            val targetChipId = when (row.intervalType) {
                TimeInterval.IntervalType.DAILY -> R.id.chip_detail_usage_daily
                TimeInterval.IntervalType.WEEKLY -> R.id.chip_detail_usage_weekly
                TimeInterval.IntervalType.TOTAL -> R.id.chip_detail_usage_total
            }
            if (binding.usageIntervalChips.checkedChipId != targetChipId) {
                binding.usageIntervalChips.check(targetChipId)
            }
            binding.usageIntervalChips.setOnCheckedStateChangeListener { _, checkedIds ->
                val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                val nextInterval = when (checkedId) {
                    R.id.chip_detail_usage_weekly -> TimeInterval.IntervalType.WEEKLY
                    R.id.chip_detail_usage_total -> TimeInterval.IntervalType.TOTAL
                    else -> TimeInterval.IntervalType.DAILY
                }
                if (nextInterval != row.intervalType) {
                    onIntervalSelected(nextInterval)
                }
            }

            binding.usageStatsMetrics.isVisible = row.hasUsageAccess
            binding.usagePermissionBanner.isVisible = !row.hasUsageAccess
            if (row.hasUsageAccess) {
                binding.usageFgTime.text = UsageFormatters.formatDuration(row.info.foregroundTimeMs)
                binding.usageLaunches.text = row.info.launchCount.toString()
                binding.usageLastUsed.text = UsageFormatters.formatLastUsed(ctx, row.info.lastUsedTimeMs)
            } else {
                binding.btnGrantUsageAccess.setOnClickListener {
                    onGrantAccessClick()
                }
            }
        }
    }

    companion object {
        private const val TYPE_STORAGE = 0
        private const val TYPE_USAGE_STATS = 1
    }
}
