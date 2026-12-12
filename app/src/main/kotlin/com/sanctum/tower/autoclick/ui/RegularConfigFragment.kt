package com.sanctum.tower.autoclick.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickForegroundService
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.databinding.FragmentAutoclickRegularBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.utils.HUI

class RegularConfigFragment : MainFragment() {

    private var _binding: FragmentAutoclickRegularBinding? = null
    private val binding get() = _binding!!

    private var scenarioId: String = ""
    private var scenario: AutoClickScenario.RegularScenario? = null
    private var permissionDialog: AutoClickPermissionDialog? = null
    private var committedAndExiting: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutoclickRegularBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.regularRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.regularRoot.applyBottomDockPadding()

        scenarioId = arguments?.getString("scenarioId").orEmpty()
        val loaded = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.RegularScenario
        if (loaded == null) {
            AutoClickLog.w("RegularConfigFragment scenario missing id=$scenarioId")
            findNavController().popBackStack()
            return
        }
        scenario = loaded

        binding.etRegularName.setText(loaded.name)
        binding.btnRegularSave.setOnClickListener {
            if (commitAndSave() != null && isAdded) {
                committedAndExiting = true
                findNavController().popBackStack()
            }
        }
        binding.btnRegularLaunchOverlay.setOnClickListener {
            launchOverlay()
        }
    }

    override fun onResume() {
        super.onResume()
        val refreshed = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.RegularScenario
        if (refreshed != null) {
            scenario = refreshed
            if (_binding != null && !binding.etRegularName.hasFocus()) {
                binding.etRegularName.setText(refreshed.name)
            }
        }
        permissionDialog?.refresh()
    }

    override fun onPause() {
        super.onPause()
        if (committedAndExiting) return
        val updated = buildUpdatedScenario() ?: return
        scenario = updated
        if (AutoClickRepository.isPendingDraft(scenarioId)) {
            AutoClickRepository.updatePendingDraft(updated)
        } else {
            AutoClickRepository.upsert(updated, requireContext())
        }
    }

    private fun buildUpdatedScenario(): AutoClickScenario.RegularScenario? {
        val latest = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.RegularScenario ?: scenario ?: return null
        val b = _binding ?: return latest
        val name = b.etRegularName.text?.toString()?.trim().orEmpty().ifEmpty { latest.name }
        return latest.copy(name = name)
    }

    private fun commitAndSave(): AutoClickScenario.RegularScenario? {
        val updated = buildUpdatedScenario() ?: return null
        scenario = updated
        AutoClickRepository.commitScenario(updated, requireContext())
        AutoClickLog.d("RegularConfigFragment committed name=\"${updated.name}\" id=${updated.id} steps=${updated.steps.size}")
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
            AutoClickLog.w("regular editor launch blocked by missing permissions")
            HUI.showToast(R.string.autoclick_perm_must_grant_first)
            showPermissionsDialog()
            return
        }
        val saved = commitAndSave() ?: return
        AutoClickLog.d("regular editor launch tap scenarioId=${saved.id} mode=${saved.mode}")
        AutoClickForegroundService.startOverlay(requireContext(), saved.id, autoStart = false)
        committedAndExiting = true
        findNavController().popBackStack()
    }

    private fun showPermissionsDialog() {
        if (!isAdded) return
        permissionDialog?.dismiss()
        permissionDialog = AutoClickPermissionDialog(requireActivity()).apply { show() }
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
