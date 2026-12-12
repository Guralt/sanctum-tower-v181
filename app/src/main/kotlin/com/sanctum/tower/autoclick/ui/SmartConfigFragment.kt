package com.sanctum.tower.autoclick.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.SmartScenarioCounters
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickForegroundService
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.databinding.FragmentAutoclickSmartBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HUI
import kotlin.math.roundToInt

class SmartConfigFragment : MainFragment() {

    private var _binding: FragmentAutoclickSmartBinding? = null
    private val binding get() = _binding!!

    private var scenarioId: String = ""
    private var scenario: AutoClickScenario.SmartScenario? = null
    private var permissionDialog: AutoClickPermissionDialog? = null
    private var committedAndExiting: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutoclickSmartBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.smartRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.smartRoot.applyBottomDockPadding()

        scenarioId = arguments?.getString("scenarioId").orEmpty()

        binding.sliderSmartOpacity.addOnChangeListener { _, value, _ ->
            _binding?.tvSmartOpacityValue?.text =
                getString(R.string.autoclick_bubble_opacity_percent, value.roundToInt())
        }
        binding.switchSmartMaxDurationUnlimited.setOnCheckedChangeListener { _, isChecked ->
            _binding?.etSmartMaxDuration?.isEnabled = !isChecked
            _binding?.tilSmartMaxDuration?.alpha = if (isChecked) 0.45f else 1f
        }

        binding.btnSmartCounters.setOnClickListener {
            saveDraftOrExisting()
            findNavController().navigate(
                R.id.nav_autoclick_counters,
                bundleOf("scenarioId" to scenarioId)
            )
        }
        binding.btnSmartSave.setOnClickListener {
            if (commitAndSave() != null && isAdded) {
                committedAndExiting = true
                findNavController().popBackStack()
            }
        }
        binding.btnSmartLaunchOverlay.setOnClickListener { launchOverlay() }

        loadScenarioIntoUi()
    }

    override fun onResume() {
        super.onResume()
        loadScenarioIntoUi()
        permissionDialog?.refresh()
    }

    override fun onPause() {
        super.onPause()
        if (committedAndExiting) return
        saveDraftOrExisting()
    }

    private fun loadScenarioIntoUi() {
        val loaded = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.SmartScenario
        if (loaded == null) {
            if (isAdded) findNavController().popBackStack()
            return
        }
        scenario = loaded
        val b = _binding ?: return
        if (!b.etSmartName.hasFocus()) {
            b.etSmartName.setText(loaded.name)
        }
        val opacity = loaded.overlayOpacityPercent.coerceIn(15, 100)
        b.sliderSmartOpacity.value = opacity.toFloat()
        b.tvSmartOpacityValue.text = getString(R.string.autoclick_bubble_opacity_percent, opacity)
        b.switchSmartMaxDurationUnlimited.isChecked = loaded.maxDurationUnlimited
        b.etSmartMaxDuration.isEnabled = !loaded.maxDurationUnlimited
        b.tilSmartMaxDuration.alpha = if (loaded.maxDurationUnlimited) 0.45f else 1f
        if (!b.etSmartMaxDuration.hasFocus()) {
            b.etSmartMaxDuration.setText(loaded.maxDurationMinutes.coerceIn(1, 1440).toString())
        }
        b.btnSmartCounters.text = getString(
            R.string.autoclick_counters_btn,
            SmartScenarioCounters.extractCounters(loaded).size
        )
    }

    private fun buildUpdatedScenario(): AutoClickScenario.SmartScenario? {
        val latestFromRepo = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.SmartScenario ?: scenario ?: return null
        val b = _binding ?: return latestFromRepo
        val name = b.etSmartName.text?.toString()?.trim().orEmpty().ifEmpty { latestFromRepo.name }
        val opacity = b.sliderSmartOpacity.value.roundToInt().coerceIn(15, 100)
        val maxDurationUnlimited = b.switchSmartMaxDurationUnlimited.isChecked
        val maxDurationMinutes = b.etSmartMaxDuration.text?.toString()?.toIntOrNull()
            ?.coerceIn(1, 1440) ?: latestFromRepo.maxDurationMinutes

        return latestFromRepo.copy(
            name = name,
            overlayOpacityPercent = opacity,
            maxDurationMinutes = maxDurationMinutes,
            maxDurationUnlimited = maxDurationUnlimited
        )
    }

    private fun saveDraftOrExisting(): AutoClickScenario.SmartScenario? {
        val updated = buildUpdatedScenario() ?: return null
        scenario = updated
        if (AutoClickRepository.isPendingDraft(scenarioId)) {
            AutoClickRepository.updatePendingDraft(updated)
        } else {
            AutoClickRepository.upsert(updated, requireContext())
        }
        return updated
    }

    private fun commitAndSave(): AutoClickScenario.SmartScenario? {
        val updated = buildUpdatedScenario() ?: return null
        scenario = updated
        AutoClickRepository.commitScenario(updated, requireContext())
        AutoClickLog.d("SmartConfigFragment committed name=\"${updated.name}\" id=${updated.id}")
        return updated
    }

    private fun launchOverlay() {
        if (!isAdded) return
        val perms = AutoClickPermissions.check(requireContext())
        if (!perms.gestureApiSupported) {
            HUI.showToast(R.string.autoclick_unsupported_android_version)
            return
        }
        if (!perms.allRequiredGranted) {
            AutoClickLog.w("neural editor launch blocked: missing permissions")
            HUI.showToast(R.string.autoclick_perm_must_grant_first)
            permissionDialog?.dismiss()
            permissionDialog = AutoClickPermissionDialog(requireActivity()).apply { show() }
            return
        }
        val saved = commitAndSave() ?: return
        AutoClickLog.d("neural editor launch tap scenarioId=${saved.id} mode=${saved.mode}")
        AutoClickForegroundService.startOverlay(requireContext(), saved.id, autoStart = false)
        committedAndExiting = true
        findNavController().popBackStack()
    }

    override fun onDestroyView() {
        permissionDialog?.dismiss()
        permissionDialog = null
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        val changingConfig = activity?.isChangingConfigurations == true
        if (isRemoving && !changingConfig && !committedAndExiting && AutoClickRepository.isPendingDraft(scenarioId)) {
            AutoClickRepository.discardPendingDraft(scenarioId, requireContext())
        }
        super.onDestroy()
    }
}
