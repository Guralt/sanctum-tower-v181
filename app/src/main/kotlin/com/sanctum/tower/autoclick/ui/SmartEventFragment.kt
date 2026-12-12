package com.sanctum.tower.autoclick.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.detection.ImageConditionTryResult
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.ConditionOperator
import com.sanctum.tower.autoclick.model.CounterComparison
import com.sanctum.tower.autoclick.model.CounterOpType
import com.sanctum.tower.autoclick.model.DetectionAreaMode
import com.sanctum.tower.autoclick.model.EventToggleChange
import com.sanctum.tower.autoclick.model.EventToggleType
import com.sanctum.tower.autoclick.model.SmartAction
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.model.SmartEvent
import com.sanctum.tower.autoclick.model.SmartNotificationImportance
import com.sanctum.tower.autoclick.model.SmartNotificationMessageType
import com.sanctum.tower.autoclick.model.SmartScenarioCounters
import com.sanctum.tower.autoclick.model.SystemActionType
import com.sanctum.tower.autoclick.model.deepCopyWithNewId
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickForegroundService
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.databinding.FragmentAutoclickEventBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment

class SmartEventFragment : MainFragment() {

    private var _binding: FragmentAutoclickEventBinding? = null
    private val binding get() = _binding!!

    private var scenarioId: String = ""
    private var eventId: String = ""
    private var scenario: AutoClickScenario.SmartScenario? = null
    private var currentEvent: SmartEvent? = null

    private lateinit var conditionsAdapter: SmartConditionsAdapter
    private lateinit var actionsAdapter: SmartActionsAdapter
    private var permissionDialog: AutoClickPermissionDialog? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutoclickEventBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.eventRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.eventRoot.applyBottomDockPadding()

        scenarioId = arguments?.getString("scenarioId").orEmpty()
        eventId = arguments?.getString("eventId").orEmpty()

        val loaded = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.SmartScenario
        val foundEvent = loaded?.events?.firstOrNull { it.id == eventId }
        if (loaded == null || foundEvent == null) {
            findNavController().popBackStack()
            return
        }
        scenario = loaded
        currentEvent = foundEvent

        conditionsAdapter = SmartConditionsAdapter(
            onPickOrCapture = { cond ->
                if (cond is SmartCondition.ImageCondition) captureTemplateForCondition(cond)
            },
            onEdit = { cond -> showEditConditionDialog(cond) },
            onDelete = { cond -> deleteCondition(cond) }
        )

        actionsAdapter = SmartActionsAdapter(
            allEventsProvider = { scenario?.events.orEmpty() },
            onPick = { act -> pickActionOnScreen(act) },
            onEdit = { act -> showEditActionDialog(act) },
            onDelete = { act -> deleteAction(act) }
        )

        binding.rvEventConditions.apply {
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            adapter = conditionsAdapter
        }
        binding.rvEventActions.apply {
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            adapter = actionsAdapter
        }

        binding.etEventName.setText(foundEvent.name)
        binding.etEventPriority.setText(foundEvent.priority.toString())
        binding.etEventRetriggerDelay.setText(foundEvent.retriggerDelayMs.toString())
        binding.switchEventEnabled.isChecked = foundEvent.enabledOnStart

        binding.btnOpAnd.setOnClickListener { setOperator(ConditionOperator.AND) }
        binding.btnOpOr.setOnClickListener { setOperator(ConditionOperator.OR) }
        binding.btnEventSave.setOnClickListener { saveEventFields() }
        binding.btnAddCondition.setOnClickListener { showAddConditionPicker() }
        binding.btnAddAction.setOnClickListener { showAddActionPicker() }

        renderEvent(foundEvent)

        val openCondId = arguments?.getString("openConditionId")
        val openActId = arguments?.getString("openActionId")
        if (!openCondId.isNullOrBlank()) {
            arguments?.remove("openConditionId")
            foundEvent.conditions.firstOrNull { it.id == openCondId }?.let { cond ->
                view.post { if (isAdded) showEditConditionDialog(cond) }
            }
        } else if (!openActId.isNullOrBlank()) {
            arguments?.remove("openActionId")
            foundEvent.actions.firstOrNull { it.id == openActId }?.let { act ->
                view.post { if (isAdded) showEditActionDialog(act) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permissionDialog?.refresh()
    }

    override fun onPause() {
        super.onPause()
        saveEventFields()
    }

    private fun setOperator(op: ConditionOperator) {
        val ev = saveEventFields() ?: return
        persistEvent(ev.copy(conditionOperator = op))
    }

    private fun saveEventFields(): SmartEvent? {
        val ev = currentEvent ?: return null
        val b = _binding ?: return ev
        val name = b.etEventName.text?.toString()?.trim().orEmpty().ifEmpty { ev.name }
        val priority = b.etEventPriority.text?.toString()?.toIntOrNull() ?: ev.priority
        val retriggerDelayMs = b.etEventRetriggerDelay.text?.toString()?.toLongOrNull()
            ?.coerceIn(0L, 60_000L) ?: ev.retriggerDelayMs
        val enabledOnStart = b.switchEventEnabled.isChecked
        val updated = ev.copy(
            name = name,
            priority = priority,
            enabledOnStart = enabledOnStart,
            retriggerDelayMs = retriggerDelayMs
        )
        persistEvent(updated)
        return updated
    }

    private fun persistEvent(updatedEvent: SmartEvent) {
        val sc = scenario ?: return
        val updatedScenario = sc.copy(
            events = sc.events.map { if (it.id == updatedEvent.id) updatedEvent else it }
        )
        scenario = updatedScenario
        currentEvent = updatedEvent
        if (AutoClickRepository.isPendingDraft(scenarioId)) {
            AutoClickRepository.updatePendingDraft(updatedScenario)
        } else {
            AutoClickRepository.upsert(updatedScenario, requireContext())
        }
        renderEvent(updatedEvent)
    }

    private fun renderEvent(ev: SmartEvent) {
        val b = _binding ?: return
        val ctx = requireContext()
        val halo = ctx.getColor(R.color.color_sanctum_halo)
        val muted = ctx.getColor(R.color.md_theme_onSurfaceVariant)
        b.btnOpAnd.setTextColor(if (ev.conditionOperator == ConditionOperator.AND) halo else muted)
        b.btnOpOr.setTextColor(if (ev.conditionOperator == ConditionOperator.OR) halo else muted)

        b.tvConditionsTitle.text = getString(R.string.autoclick_conditions_title, ev.conditions.size)
        b.tvActionsTitle.text = getString(R.string.autoclick_actions_title, ev.actions.size)
        b.tvEventNoConditionHint.visibility = if (ev.conditions.isEmpty()) View.VISIBLE else View.GONE
        b.tvEventNoActionHint.visibility = if (ev.actions.isEmpty()) View.VISIBLE else View.GONE
        conditionsAdapter.submitList(ev.conditions)
        actionsAdapter.submitList(ev.actions)
    }

    private fun showAddConditionPicker() {
        if (!isAdded) return
        val items = arrayOf(
            getString(R.string.autoclick_cond_image),
            getString(R.string.autoclick_cond_timer),
            getString(R.string.autoclick_cond_counter),
            getString(R.string.autoclick_cond_broadcast)
        )
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.autoclick_add_condition)
            .setItems(items) { _, which ->
                val newCond: SmartCondition = when (which) {
                    0 -> SmartCondition.ImageCondition(name = getString(R.string.autoclick_cond_image))
                    1 -> SmartCondition.TimerCondition(name = getString(R.string.autoclick_cond_timer))
                    2 -> SmartCondition.CounterCondition(name = getString(R.string.autoclick_cond_counter))
                    else -> SmartCondition.BroadcastCondition(name = getString(R.string.autoclick_cond_broadcast))
                }
                val ev = saveEventFields() ?: return@setItems
                persistEvent(ev.copy(conditions = ev.conditions + newCond))
                if (newCond is SmartCondition.ImageCondition) {
                    captureTemplateForCondition(newCond)
                } else {
                    showEditConditionDialog(newCond)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAddActionPicker() {
        if (!isAdded) return
        val ctx = requireActivity()
        val dp = resources.displayMetrics.density
        val pad = (16f * dp).toInt()
        val scroll = ScrollView(ctx)
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        scroll.addView(list)

        var dialog: AlertDialog? = null

        fun addPickRow(title: String, desc: String?, onClick: () -> Unit) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_glass_tile)
                setPadding((12f * dp).toInt(), (10f * dp).toInt(), (12f * dp).toInt(), (10f * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6f * dp).toInt() }
                isClickable = true
                isFocusable = true
            }
            row.addView(
                MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                    text = title
                    setTextColor(ctx.getColor(R.color.md_theme_onSurface))
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
            )
            if (!desc.isNullOrBlank()) {
                row.addView(
                    MaterialTextView(ctx).apply {
                        text = desc
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                    }
                )
            }
            row.setOnClickListener {
                dialog?.dismiss()
                onClick()
            }
            list.addView(row)
        }

        fun addNew(newAct: SmartAction) {
            val ev = saveEventFields() ?: return
            persistEvent(ev.copy(actions = ev.actions + newAct))
            showEditActionDialog(newAct)
        }

        addPickRow(
            getString(R.string.autoclick_dumb_action_copy_title),
            getString(R.string.autoclick_dumb_action_copy_neural_desc)
        ) {
            showCopySmartActionPickerDialog()
        }
        addPickRow(getString(R.string.autoclick_act_click), null) {
            addNew(SmartAction.ClickAction(name = getString(R.string.autoclick_act_click)))
        }
        addPickRow(getString(R.string.autoclick_act_swipe), null) {
            addNew(SmartAction.SwipeAction(name = getString(R.string.autoclick_act_swipe)))
        }
        addPickRow(getString(R.string.autoclick_act_pause), null) {
            addNew(SmartAction.PauseAction(name = getString(R.string.autoclick_act_pause)))
        }
        addPickRow(getString(R.string.autoclick_act_counter), null) {
            addNew(SmartAction.CounterOperationAction(name = getString(R.string.autoclick_act_counter)))
        }
        addPickRow(getString(R.string.autoclick_act_toggle_event), null) {
            addNew(
                SmartAction.ToggleEventAction(
                    name = getString(R.string.autoclick_act_toggle_event),
                    changes = emptyList()
                )
            )
        }
        addPickRow(getString(R.string.autoclick_act_intent), null) {
            addNew(SmartAction.IntentAction(name = getString(R.string.autoclick_act_intent), isBroadcast = false))
        }
        addPickRow(
            getString(R.string.autoclick_act_write_text),
            getString(R.string.autoclick_act_write_text_desc)
        ) {
            addNew(SmartAction.WriteTextAction(name = getString(R.string.autoclick_act_write_text)))
        }
        addPickRow(
            getString(R.string.autoclick_act_system),
            getString(R.string.autoclick_act_system_desc)
        ) {
            addNew(SmartAction.SystemAction(name = getString(R.string.autoclick_act_system)))
        }
        addPickRow(
            getString(R.string.autoclick_act_notification),
            getString(R.string.autoclick_act_notification_desc)
        ) {
            addNew(SmartAction.NotificationAction(name = getString(R.string.autoclick_act_notification)))
        }

        dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.autoclick_add_action)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun showCopySmartActionPickerDialog() {
        if (!isAdded) return
        val ctx = requireActivity()
        val liveScenario = scenario
        val repoSmarts = AutoClickRepository.getAll(ctx)
            .filterIsInstance<AutoClickScenario.SmartScenario>()
            .filter { liveScenario == null || it.id != liveScenario.id }
        val allSmarts = listOfNotNull(liveScenario) + repoSmarts

        data class CopyCandidate(
            val scenarioName: String,
            val eventName: String,
            val action: SmartAction
        )

        val candidates = buildList {
            allSmarts.forEach { scItem ->
                scItem.events.forEach { evItem ->
                    evItem.actions.forEach { act ->
                        add(CopyCandidate(scItem.name, evItem.name, act))
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.autoclick_smart_copy_picker_title)
                .setMessage(R.string.autoclick_dumb_copy_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        val labels = candidates.map { c ->
            val actTitle = formatSmartActionLabel(c.action)
            val origin = getString(R.string.autoclick_smart_copy_item_title, c.scenarioName, c.eventName)
            "$actTitle\n$origin"
        }.toTypedArray()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.autoclick_smart_copy_picker_title)
            .setItems(labels) { _, which ->
                val picked = candidates[which].action.deepCopyWithNewId()
                val ev = saveEventFields() ?: return@setItems
                persistEvent(ev.copy(actions = ev.actions + picked))
                showEditActionDialog(picked)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun formatSmartActionLabel(act: SmartAction): String = when (act) {
        is SmartAction.ClickAction -> if (act.clickOnDetected) {
            getString(R.string.autoclick_step_click_detected_title)
        } else {
            getString(R.string.autoclick_step_click_title, act.x, act.y)
        }
        is SmartAction.SwipeAction -> getString(
            R.string.autoclick_step_swipe_title,
            act.fromX, act.fromY, act.toX, act.toY
        )
        is SmartAction.PauseAction -> getString(R.string.autoclick_step_pause_title, act.pauseDurationMs)
        is SmartAction.CounterOperationAction -> {
            val valRef = act.valueCounterName?.trim().orEmpty()
            if (valRef.isNotEmpty()) {
                getString(R.string.autoclick_step_counter_ref_title, act.counterName, act.operation.symbol(), valRef)
            } else {
                getString(R.string.autoclick_step_counter_title, act.counterName, act.operation.symbol(), act.value)
            }
        }
        is SmartAction.ToggleEventAction -> if (act.stopScenario) {
            getString(R.string.autoclick_step_stop_scenario)
        } else {
            val count = act.effectiveChanges().size
            if (count == 0) getString(R.string.autoclick_step_toggle_none_title)
            else getString(R.string.autoclick_step_toggle_multi_title, count)
        }
        is SmartAction.IntentAction -> getString(
            R.string.autoclick_step_intent_title,
            act.name.ifBlank { act.action.ifBlank { act.packageName.ifBlank { "—" } } }
        )
        is SmartAction.WriteTextAction -> getString(
            R.string.autoclick_step_write_text_title,
            act.text.ifBlank { act.name }
        )
        is SmartAction.SystemAction -> {
            val label = getString(
                when (act.type) {
                    SystemActionType.BACK -> R.string.autoclick_system_type_back
                    SystemActionType.HOME -> R.string.autoclick_system_type_home
                    SystemActionType.RECENT_APPS -> R.string.autoclick_system_type_recents
                }
            )
            getString(R.string.autoclick_step_system_title, label)
        }
        is SmartAction.NotificationAction -> getString(
            R.string.autoclick_step_notification_title,
            act.message.ifBlank { act.name }
        )
    }

    private fun deleteCondition(cond: SmartCondition) {
        val ev = saveEventFields() ?: return
        persistEvent(ev.copy(conditions = ev.conditions.filterNot { it.id == cond.id }))
    }

    private fun deleteAction(act: SmartAction) {
        val ev = saveEventFields() ?: return
        persistEvent(ev.copy(actions = ev.actions.filterNot { it.id == act.id }))
    }

    private fun captureTemplateForCondition(cond: SmartCondition.ImageCondition) {
        if (!isAdded) return
        if (!AutoClickPermissions.isOverlayGranted(requireContext())) {
            showPermissionsDialog()
            return
        }
        AutoClickForegroundService.captureTemplate(requireContext()) { crop ->
            val ev = currentEvent ?: return@captureTemplate
            val updatedCond = cond.copy(
                templatePath = crop.templatePath,
                width = crop.width,
                height = crop.height,
                areaLeft = if (cond.detectionAreaMode == DetectionAreaMode.IN_AREA && cond.areaRight > cond.areaLeft) {
                    cond.areaLeft
                } else crop.left,
                areaTop = if (cond.detectionAreaMode == DetectionAreaMode.IN_AREA && cond.areaBottom > cond.areaTop) {
                    cond.areaTop
                } else crop.top,
                areaRight = if (cond.detectionAreaMode == DetectionAreaMode.IN_AREA && cond.areaRight > cond.areaLeft) {
                    cond.areaRight
                } else crop.right,
                areaBottom = if (cond.detectionAreaMode == DetectionAreaMode.IN_AREA && cond.areaBottom > cond.areaTop) {
                    cond.areaBottom
                } else crop.bottom
            )
            val nextEv = ev.copy(
                conditions = ev.conditions.map { if (it.id == cond.id) updatedCond else it }
            )
            view?.post {
                if (isAdded) persistEvent(nextEv)
            }
        }
    }

    private fun pickAreaForCondition(
        cond: SmartCondition.ImageCondition,
        onAreaUpdated: (SmartCondition.ImageCondition) -> Unit
    ) {
        if (!isAdded) return
        if (!AutoClickPermissions.isOverlayGranted(requireContext())) {
            showPermissionsDialog()
            return
        }
        AutoClickForegroundService.pickArea(
            requireContext(),
            cond.areaLeft,
            cond.areaTop,
            cond.areaRight,
            cond.areaBottom
        ) { l, t, r, b ->
            val ev = currentEvent ?: return@pickArea
            val updatedCond = cond.copy(
                detectionAreaMode = DetectionAreaMode.IN_AREA,
                areaLeft = l,
                areaTop = t,
                areaRight = r,
                areaBottom = b
            )
            val nextEv = ev.copy(
                conditions = ev.conditions.map { if (it.id == cond.id) updatedCond else it }
            )
            view?.post {
                if (isAdded) {
                    persistEvent(nextEv)
                    onAreaUpdated(updatedCond)
                }
            }
        }
    }

    private fun pickActionOnScreen(act: SmartAction) {
        if (!isAdded) return
        if (!AutoClickPermissions.isOverlayGranted(requireContext())) {
            showPermissionsDialog()
            return
        }
        when (act) {
            is SmartAction.ClickAction -> {
                val ix = if (act.clickOnDetected) null else act.x
                val iy = if (act.clickOnDetected) null else act.y
                AutoClickForegroundService.pickPoint(requireContext(), ix, iy) { px, py ->
                    val ev = currentEvent ?: return@pickPoint
                    val updatedAct = act.copy(clickOnDetected = false, x = px, y = py)
                    val nextEv = ev.copy(
                        actions = ev.actions.map { if (it.id == act.id) updatedAct else it }
                    )
                    view?.post { if (isAdded) persistEvent(nextEv) }
                }
            }
            is SmartAction.SwipeAction -> {
                AutoClickForegroundService.pickSwipe(
                    requireContext(),
                    act.fromX,
                    act.fromY,
                    act.toX,
                    act.toY,
                    act.swipeDurationMs,
                    act.waypoints
                ) { res ->
                    val ev = currentEvent ?: return@pickSwipe
                    val updatedAct = act.copy(
                        fromX = res.fromX,
                        fromY = res.fromY,
                        toX = res.toX,
                        toY = res.toY,
                        swipeDurationMs = res.swipeDurationMs,
                        waypoints = res.waypoints
                    )
                    val nextEv = ev.copy(
                        actions = ev.actions.map { if (it.id == act.id) updatedAct else it }
                    )
                    view?.post { if (isAdded) persistEvent(nextEv) }
                }
            }
            else -> Unit
        }
    }

    private fun showEditConditionDialog(
        cond: SmartCondition,
        lastTryResult: ImageConditionTryResult? = null
    ) {
        if (!isAdded) return
        val ctx = requireActivity()
        val dp = resources.displayMetrics.density
        val pad = (16f * dp).toInt()
        val scroll = ScrollView(ctx)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        scroll.addView(container)

        fun addFieldWithLayout(
            target: LinearLayout = container,
            label: String,
            initial: String,
            numeric: Boolean = false,
            singleLine: Boolean = true
        ): Pair<TextInputLayout, TextInputEditText> {
            val til = TextInputLayout(ctx).apply {
                hint = label
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6f * dp).toInt() }
            }
            val et = TextInputEditText(ctx).apply {
                setText(initial)
                isSingleLine = singleLine
                if (!singleLine) minLines = 2
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            }
            til.addView(et)
            target.addView(til)
            return til to et
        }

        fun addField(label: String, initial: String, numeric: Boolean = false): TextInputEditText {
            val til = TextInputLayout(ctx).apply { hint = label }
            val et = TextInputEditText(ctx).apply {
                setText(initial)
                isSingleLine = true
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            }
            til.addView(et)
            container.addView(til)
            return et
        }

        when (cond) {
            is SmartCondition.ImageCondition -> {
                val etName = addField(getString(R.string.autoclick_field_name), cond.name)
                val tvThresh = MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                    text = getString(R.string.autoclick_threshold_label, cond.thresholdPercent)
                    setPadding(0, pad / 2, 0, 0)
                }
                container.addView(tvThresh)
                val slider = Slider(ctx).apply {
                    valueFrom = 50f
                    valueTo = 99f
                    stepSize = 1f
                    value = cond.thresholdPercent.coerceIn(50, 99).toFloat()
                    addOnChangeListener { _, v, _ ->
                        tvThresh.text = getString(R.string.autoclick_threshold_label, v.toInt())
                    }
                }
                container.addView(slider)

                val tvMode = MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                    setText(R.string.autoclick_detection_mode_label)
                    setPadding(0, pad / 3, 0, 0)
                }
                container.addView(tvMode)

                val rgMode = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
                val rbWhole = RadioButton(ctx).apply {
                    id = View.generateViewId()
                    setText(R.string.autoclick_area_whole)
                }
                val rbInArea = RadioButton(ctx).apply {
                    id = View.generateViewId()
                    setText(R.string.autoclick_area_in_area)
                }
                val rbExact = RadioButton(ctx).apply {
                    id = View.generateViewId()
                    setText(R.string.autoclick_area_exact)
                }
                rgMode.addView(rbWhole)
                rgMode.addView(rbInArea)
                rgMode.addView(rbExact)
                when (cond.detectionAreaMode) {
                    DetectionAreaMode.WHOLE_SCREEN -> rbWhole.isChecked = true
                    DetectionAreaMode.IN_AREA -> rbInArea.isChecked = true
                    DetectionAreaMode.EXACT -> rbExact.isChecked = true
                }
                container.addView(rgMode)

                val swVisible = MaterialSwitch(ctx).apply {
                    setText(R.string.autoclick_must_be_detected)
                    isChecked = cond.shouldBeDetected
                }
                container.addView(swVisible)

                if (lastTryResult != null) {
                    val resultBox = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setPadding(pad * 2 / 3, pad / 2, pad * 2 / 3, pad / 2)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = pad / 3
                            bottomMargin = pad / 3
                        }
                    }
                    val tvResult = MaterialTextView(ctx).apply {
                        val err = lastTryResult.errorMessage
                        text = when {
                            err != null -> err
                            lastTryResult.matched -> getString(
                                R.string.autoclick_try_matched,
                                lastTryResult.bestConfidencePercent,
                                lastTryResult.thresholdPercent
                            )
                            else -> getString(
                                R.string.autoclick_try_not_found,
                                lastTryResult.bestConfidencePercent,
                                lastTryResult.thresholdPercent
                            )
                        }
                        setTextColor(
                            ctx.getColor(
                                when {
                                    lastTryResult.errorMessage != null -> R.color.md_theme_error
                                    lastTryResult.matched -> R.color.color_debloat_safe
                                    else -> R.color.md_theme_error
                                }
                            )
                        )
                    }
                    resultBox.addView(tvResult)
                    val suggested = lastTryResult.suggestedThresholdPercent
                    if (suggested != null) {
                        val tvSuggest = MaterialTextView(ctx).apply {
                            text = getString(
                                R.string.autoclick_try_suggest_threshold,
                                lastTryResult.bestConfidencePercent,
                                suggested
                            )
                            setTextColor(ctx.getColor(R.color.color_tracker_badge_text))
                            setPadding(0, pad / 4, 0, 0)
                        }
                        resultBox.addView(tvSuggest)
                    }
                    if (!lastTryResult.shouldBeDetected && lastTryResult.errorMessage == null) {
                        val tvInverted = MaterialTextView(ctx).apply {
                            setText(R.string.autoclick_try_inverted_note)
                            setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                            setPadding(0, pad / 4, 0, 0)
                        }
                        resultBox.addView(tvInverted)
                    }
                    container.addView(resultBox)
                }

                val btnCapture = MaterialButton(ctx).apply {
                    setText(R.string.autoclick_capture_template)
                }
                val btnPickArea = MaterialButton(ctx).apply {
                    text = getString(R.string.autoclick_area_in_area) + "…"
                }
                val btnTryCondition = MaterialButton(ctx).apply {
                    setText(R.string.autoclick_try_condition)
                }
                container.addView(btnCapture)
                container.addView(btnPickArea)
                container.addView(btnTryCondition)

                fun buildUpdatedCond(): SmartCondition.ImageCondition {
                    val areaMode = when (rgMode.checkedRadioButtonId) {
                        rbInArea.id -> DetectionAreaMode.IN_AREA
                        rbExact.id -> DetectionAreaMode.EXACT
                        else -> DetectionAreaMode.WHOLE_SCREEN
                    }
                    val latestCond = currentEvent?.conditions
                        ?.filterIsInstance<SmartCondition.ImageCondition>()
                        ?.firstOrNull { it.id == cond.id } ?: cond
                    return latestCond.copy(
                        name = etName.text?.toString()?.trim().orEmpty().ifEmpty { cond.name },
                        thresholdPercent = slider.value.toInt(),
                        detectionAreaMode = areaMode,
                        shouldBeDetected = swVisible.isChecked
                    )
                }

                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_cond_image)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceCondition(buildUpdatedCond())
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()

                btnCapture.setOnClickListener {
                    dialog.dismiss()
                    captureTemplateForCondition(cond)
                }
                btnPickArea.setOnClickListener {
                    dialog.dismiss()
                    pickAreaForCondition(cond) {}
                }
                btnTryCondition.setOnClickListener {
                    val updatedCond = buildUpdatedCond()
                    replaceCondition(updatedCond)
                    dialog.dismiss()
                    val qualityPx = scenario?.detectionQualityPx ?: 1200
                    AutoClickForegroundService.tryCondition(requireContext(), updatedCond, qualityPx) { result ->
                        view?.post {
                            if (isAdded) {
                                showEditConditionDialog(updatedCond, result)
                            }
                        }
                    }
                }
                dialog.show()
            }

            is SmartCondition.TimerCondition -> {
                val etName = addField(getString(R.string.autoclick_field_name), cond.name)
                val etDur = addField("Timer duration (ms)", cond.durationMs.toString(), numeric = true)
                val swRestart = MaterialSwitch(ctx).apply {
                    text = "Restart timer after trigger"
                    isChecked = cond.restartWhenMatched
                }
                container.addView(swRestart)
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_cond_timer)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceCondition(
                            cond.copy(
                                name = etName.text?.toString()?.trim().orEmpty().ifEmpty { cond.name },
                                durationMs = etDur.text?.toString()?.toLongOrNull()?.coerceAtLeast(100L)
                                    ?: cond.durationMs,
                                restartWhenMatched = swRestart.isChecked
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            is SmartCondition.CounterCondition -> {
                val (tilCounter, etCounter) = addFieldWithLayout(
                    container,
                    getString(R.string.autoclick_counter_name_hint),
                    cond.counterName
                )
                val btnPickCounter = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(R.string.autoclick_counter_pick_btn)
                    setOnClickListener {
                        showCounterPickerDialog { picked ->
                            tilCounter.error = null
                            etCounter.setText(picked)
                        }
                    }
                }
                container.addView(btnPickCounter)
                val rgCmp = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
                val radios = CounterComparison.entries.map { cmp ->
                    RadioButton(ctx).apply {
                        id = View.generateViewId()
                        text = "${cmp.symbol()} (${cmp.name})"
                        tag = cmp
                        isChecked = cmp == cond.comparison
                    }.also { rgCmp.addView(it) }
                }
                container.addView(rgCmp)
                val etVal = addField(
                    getString(R.string.autoclick_counter_value_hint),
                    cond.value.toString(),
                    numeric = true
                )
                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_cond_counter)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val cName = etCounter.text?.toString()?.trim().orEmpty()
                        if (cName.isEmpty()) {
                            tilCounter.error = getString(R.string.autoclick_field_required)
                            return@setOnClickListener
                        }
                        tilCounter.error = null
                        val pickedCmp = radios.firstOrNull { it.id == rgCmp.checkedRadioButtonId }
                            ?.tag as? CounterComparison ?: cond.comparison
                        replaceCondition(
                            cond.copy(
                                counterName = cName,
                                comparison = pickedCmp,
                                value = etVal.text?.toString()?.toIntOrNull() ?: cond.value
                            )
                        )
                        dialog.dismiss()
                    }
                }
                dialog.show()
            }

            is SmartCondition.BroadcastCondition -> {
                val etName = addField(getString(R.string.autoclick_field_name), cond.name)
                val etAction = addField(getString(R.string.autoclick_broadcast_action_hint), cond.action)
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_cond_broadcast)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceCondition(
                            cond.copy(
                                name = etName.text?.toString()?.trim().orEmpty().ifEmpty { cond.name },
                                action = etAction.text?.toString()?.trim().orEmpty()
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun showEditActionDialog(act: SmartAction) {
        if (!isAdded) return
        val ctx = requireActivity()
        val dp = resources.displayMetrics.density
        val pad = (16f * dp).toInt()
        val scroll = ScrollView(ctx)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        scroll.addView(container)

        fun addFieldWithLayout(
            target: LinearLayout = container,
            label: String,
            initial: String,
            numeric: Boolean = false,
            singleLine: Boolean = true
        ): Pair<TextInputLayout, TextInputEditText> {
            val til = TextInputLayout(ctx).apply {
                hint = label
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6f * dp).toInt() }
            }
            val et = TextInputEditText(ctx).apply {
                setText(initial)
                isSingleLine = singleLine
                if (!singleLine) minLines = 2
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            }
            til.addView(et)
            target.addView(til)
            return til to et
        }

        fun addField(label: String, initial: String, numeric: Boolean = false): TextInputEditText =
            addFieldWithLayout(container, label, initial, numeric).second

        fun styleSegmentedButton(btn: MaterialButton, active: Boolean) {
            val halo = ctx.getColor(R.color.color_sanctum_halo)
            val muted = ctx.getColor(R.color.md_theme_onSurfaceVariant)
            val borderActive = ColorStateList.valueOf(ctx.getColor(R.color.color_glass_border_strong))
            val borderMuted = ColorStateList.valueOf(ctx.getColor(R.color.color_glass_border))
            btn.setTextColor(if (active) halo else muted)
            btn.strokeColor = if (active) borderActive else borderMuted
        }

        when (act) {
            is SmartAction.ClickAction -> {
                val swDetected = MaterialSwitch(ctx).apply {
                    setText(R.string.autoclick_click_on_detected)
                    isChecked = act.clickOnDetected
                }
                container.addView(swDetected)
                val etX = addField("X (px)", act.x.toString(), numeric = true)
                val etY = addField("Y (px)", act.y.toString(), numeric = true)
                val etDur = addField("Press duration (ms)", act.pressDurationMs.toString(), numeric = true)
                val btnPick = MaterialButton(ctx).apply {
                    setText(R.string.autoclick_pick_on_screen)
                }
                container.addView(btnPick)

                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_click)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceAction(
                            act.copy(
                                clickOnDetected = swDetected.isChecked,
                                x = etX.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.x,
                                y = etY.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.y,
                                pressDurationMs = etDur.text?.toString()?.toLongOrNull()?.coerceIn(1L, 59_999L)
                                    ?: act.pressDurationMs
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                btnPick.setOnClickListener {
                    dialog.dismiss()
                    pickActionOnScreen(act)
                }
                dialog.show()
            }

            is SmartAction.SwipeAction -> {
                val etFx = addField("Start X (px)", act.fromX.toString(), numeric = true)
                val etFy = addField("Start Y (px)", act.fromY.toString(), numeric = true)
                val etTx = addField("End X (px)", act.toX.toString(), numeric = true)
                val etTy = addField("End Y (px)", act.toY.toString(), numeric = true)
                val etDur = addField("Swipe duration (ms)", act.swipeDurationMs.toString(), numeric = true)
                val btnPick = MaterialButton(ctx).apply {
                    setText(R.string.autoclick_pick_on_screen)
                }
                container.addView(btnPick)

                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_swipe)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceAction(
                            act.copy(
                                fromX = etFx.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.fromX,
                                fromY = etFy.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.fromY,
                                toX = etTx.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.toX,
                                toY = etTy.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.toY,
                                swipeDurationMs = etDur.text?.toString()?.toLongOrNull()?.coerceIn(1L, 59_999L)
                                    ?: act.swipeDurationMs
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                btnPick.setOnClickListener {
                    dialog.dismiss()
                    pickActionOnScreen(act)
                }
                dialog.show()
            }

            is SmartAction.PauseAction -> {
                val etDur = addField("Pause duration (ms)", act.pauseDurationMs.toString(), numeric = true)
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_pause)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceAction(
                            act.copy(
                                pauseDurationMs = etDur.text?.toString()?.toLongOrNull()?.coerceIn(1L, 3_600_000L)
                                    ?: act.pauseDurationMs
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            is SmartAction.CounterOperationAction -> {
                val (tilCounterName, etCounterName) = addFieldWithLayout(
                    container,
                    getString(R.string.autoclick_counter_name_hint),
                    act.counterName
                )
                val btnPickTarget = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(R.string.autoclick_counter_pick_btn)
                    setOnClickListener {
                        showCounterPickerDialog { picked ->
                            tilCounterName.error = null
                            etCounterName.setText(picked)
                        }
                    }
                }
                container.addView(btnPickTarget)

                val rgOp = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
                val opRadios = CounterOpType.entries.map { op ->
                    RadioButton(ctx).apply {
                        id = View.generateViewId()
                        text = op.name
                        tag = op
                        isChecked = op == act.operation
                    }.also { rgOp.addView(it) }
                }
                container.addView(rgOp)

                var useCounterRef = !act.valueCounterName.isNullOrBlank()
                val modeRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (6f * dp).toInt(); bottomMargin = (6f * dp).toInt() }
                }
                val btnModeNum = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply { setText(R.string.autoclick_counter_val_literal) }
                val btnModeRef = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply { setText(R.string.autoclick_counter_val_ref) }
                modeRow.addView(btnModeNum, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6f * dp).toInt()
                })
                modeRow.addView(btnModeRef, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                container.addView(modeRow)

                val (tilValLiteral, etValLiteral) = addFieldWithLayout(
                    container,
                    getString(R.string.autoclick_counter_value_hint),
                    act.value.toString(),
                    numeric = true
                )
                val (tilValRef, etValRef) = addFieldWithLayout(
                    container,
                    getString(R.string.autoclick_counter_val_ref_hint),
                    act.valueCounterName.orEmpty()
                )
                val btnPickValRef = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(R.string.autoclick_counter_pick_btn)
                    setOnClickListener {
                        showCounterPickerDialog { picked ->
                            tilValRef.error = null
                            etValRef.setText(picked)
                        }
                    }
                }
                container.addView(btnPickValRef)

                fun syncOperandMode() {
                    styleSegmentedButton(btnModeNum, !useCounterRef)
                    styleSegmentedButton(btnModeRef, useCounterRef)
                    tilValLiteral.visibility = if (!useCounterRef) View.VISIBLE else View.GONE
                    tilValRef.visibility = if (useCounterRef) View.VISIBLE else View.GONE
                    btnPickValRef.visibility = if (useCounterRef) View.VISIBLE else View.GONE
                    if (!useCounterRef) tilValRef.error = null
                }
                syncOperandMode()
                btnModeNum.setOnClickListener {
                    useCounterRef = false
                    syncOperandMode()
                }
                btnModeRef.setOnClickListener {
                    useCounterRef = true
                    syncOperandMode()
                }

                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_counter)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()

                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val counterName = etCounterName.text?.toString()?.trim().orEmpty()
                        if (counterName.isEmpty()) {
                            tilCounterName.error = getString(R.string.autoclick_field_required)
                            return@setOnClickListener
                        }
                        tilCounterName.error = null
                        val refName = if (useCounterRef) {
                            val r = etValRef.text?.toString()?.trim().orEmpty()
                            if (r.isEmpty()) {
                                tilValRef.error = getString(R.string.autoclick_field_required)
                                return@setOnClickListener
                            }
                            tilValRef.error = null
                            r
                        } else null

                        val pickedOp = opRadios.firstOrNull { it.id == rgOp.checkedRadioButtonId }
                            ?.tag as? CounterOpType ?: act.operation
                        replaceAction(
                            act.copy(
                                counterName = counterName,
                                operation = pickedOp,
                                value = etValLiteral.text?.toString()?.toIntOrNull() ?: act.value,
                                valueCounterName = refName
                            )
                        )
                        dialog.dismiss()
                    }
                }
                dialog.show()
            }

            is SmartAction.ToggleEventAction -> {
                val swStop = MaterialSwitch(ctx).apply {
                    setText(R.string.autoclick_step_stop_scenario)
                    isChecked = act.stopScenario
                }
                container.addView(swStop)

                val selectedMap = LinkedHashMap<String, EventToggleType>().apply {
                    act.effectiveChanges().forEach { put(it.targetEventId, it.toggleType) }
                }
                var changeAll = act.toggleAll
                var changeAllType = act.toggleAllType

                val swChangeAll = MaterialSwitch(ctx).apply {
                    setText(R.string.autoclick_toggle_change_all)
                    isChecked = changeAll
                }
                container.addView(swChangeAll)

                val allTypesRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8f * dp).toInt() }
                }
                val btnAllEnable = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply {
                        setText(R.string.autoclick_toggle_enable_btn)
                        minWidth = 0
                        minimumWidth = 0
                        insetTop = 0
                        insetBottom = 0
                        setPadding((6f * dp).toInt(), 0, (6f * dp).toInt(), 0)
                    }
                val btnAllToggle = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply {
                        setText(R.string.autoclick_toggle_toggle_btn)
                        minWidth = 0
                        minimumWidth = 0
                        insetTop = 0
                        insetBottom = 0
                        setPadding((6f * dp).toInt(), 0, (6f * dp).toInt(), 0)
                    }
                val btnAllDisable = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply {
                        setText(R.string.autoclick_toggle_disable_btn)
                        minWidth = 0
                        minimumWidth = 0
                        insetTop = 0
                        insetBottom = 0
                        setPadding((6f * dp).toInt(), 0, (6f * dp).toInt(), 0)
                    }
                allTypesRow.addView(btnAllEnable, LinearLayout.LayoutParams(0, (36f * dp).toInt(), 1f).apply {
                    marginEnd = (4f * dp).toInt()
                })
                allTypesRow.addView(btnAllToggle, LinearLayout.LayoutParams(0, (36f * dp).toInt(), 1f).apply {
                    marginEnd = (4f * dp).toInt()
                })
                allTypesRow.addView(btnAllDisable, LinearLayout.LayoutParams(0, (36f * dp).toInt(), 1f))
                container.addView(allTypesRow)

                val tvEmpty = MaterialTextView(ctx).apply {
                    setText(R.string.autoclick_toggle_empty)
                    setBackgroundResource(R.drawable.bg_glass_warning_card)
                    setTextColor(ctx.getColor(R.color.md_theme_error))
                    textSize = 12f
                    setPadding((10f * dp).toInt(), (8f * dp).toInt(), (10f * dp).toInt(), (8f * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8f * dp).toInt() }
                }
                container.addView(tvEmpty)

                val tvHeader = MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                    setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (4f * dp).toInt() }
                }
                container.addView(tvHeader)

                val eventsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                container.addView(eventsContainer)

                val allEvents = scenario?.events.orEmpty()
                fun rebuildToggleUi() {
                    swChangeAll.isEnabled = !swStop.isChecked
                    allTypesRow.visibility = if (!swStop.isChecked && changeAll) View.VISIBLE else View.GONE
                    styleSegmentedButton(btnAllEnable, changeAllType == EventToggleType.ENABLE)
                    styleSegmentedButton(btnAllToggle, changeAllType == EventToggleType.TOGGLE)
                    styleSegmentedButton(btnAllDisable, changeAllType == EventToggleType.DISABLE)
                    tvEmpty.visibility = if (!swStop.isChecked && selectedMap.isEmpty()) View.VISIBLE else View.GONE
                    tvHeader.text = getString(R.string.autoclick_toggle_events_label, selectedMap.size)
                    eventsContainer.visibility = if (swStop.isChecked) View.GONE else View.VISIBLE

                    eventsContainer.removeAllViews()
                    allEvents.forEach { evItem ->
                        val isSelected = selectedMap.containsKey(evItem.id)
                        val rowType = if (changeAll) changeAllType else (selectedMap[evItem.id] ?: EventToggleType.TOGGLE)
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.bg_glass_tile)
                            setPadding((8f * dp).toInt(), (6f * dp).toInt(), (8f * dp).toInt(), (6f * dp).toInt())
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = (4f * dp).toInt() }
                        }
                        val cb = MaterialCheckBox(ctx).apply {
                            text = evItem.name
                            isChecked = isSelected
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            setOnCheckedChangeListener { _, checked ->
                                if (checked) {
                                    selectedMap[evItem.id] = if (changeAll) changeAllType else EventToggleType.TOGGLE
                                } else {
                                    selectedMap.remove(evItem.id)
                                }
                                rebuildToggleUi()
                            }
                        }
                        row.addView(cb)

                        val btnType = MaterialButton(
                            ctx,
                            null,
                            com.google.android.material.R.attr.materialButtonOutlinedStyle
                        ).apply {
                            text = rowType.symbol()
                            isEnabled = isSelected && !changeAll
                            alpha = if (isSelected) 1f else 0.35f
                            minWidth = 0
                            minimumWidth = (44f * dp).toInt()
                            insetTop = 0
                            insetBottom = 0
                            setPadding(0, 0, 0, 0)
                            setOnClickListener {
                                val next = when (selectedMap[evItem.id] ?: EventToggleType.TOGGLE) {
                                    EventToggleType.ENABLE -> EventToggleType.TOGGLE
                                    EventToggleType.TOGGLE -> EventToggleType.DISABLE
                                    EventToggleType.DISABLE -> EventToggleType.ENABLE
                                }
                                selectedMap[evItem.id] = next
                                rebuildToggleUi()
                            }
                        }
                        row.addView(btnType, LinearLayout.LayoutParams((44f * dp).toInt(), (34f * dp).toInt()))
                        eventsContainer.addView(row)
                    }
                }

                btnAllEnable.setOnClickListener { changeAllType = EventToggleType.ENABLE; rebuildToggleUi() }
                btnAllToggle.setOnClickListener { changeAllType = EventToggleType.TOGGLE; rebuildToggleUi() }
                btnAllDisable.setOnClickListener { changeAllType = EventToggleType.DISABLE; rebuildToggleUi() }
                swChangeAll.setOnCheckedChangeListener { _, checked ->
                    changeAll = checked
                    rebuildToggleUi()
                }
                swStop.setOnCheckedChangeListener { _, _ -> rebuildToggleUi() }
                rebuildToggleUi()

                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_toggle_event)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val newChanges = selectedMap.entries.map { (id, type) ->
                            EventToggleChange(
                                targetEventId = id,
                                toggleType = if (changeAll) changeAllType else type
                            )
                        }
                        replaceAction(
                            act.copy(
                                targetEventId = newChanges.firstOrNull()?.targetEventId.orEmpty(),
                                toggleType = newChanges.firstOrNull()?.toggleType ?: changeAllType,
                                stopScenario = swStop.isChecked,
                                toggleAll = changeAll,
                                toggleAllType = changeAllType,
                                changes = newChanges
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            is SmartAction.IntentAction -> {
                val etName = addField(getString(R.string.autoclick_field_name), act.name)

                val simplePane = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val advancedPane = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                }
                container.addView(simplePane)
                container.addView(advancedPane)

                // Simple tab
                var isBroadcastMode = act.isBroadcast
                val tvType = MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                    setText(R.string.autoclick_intent_type_label)
                    setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                    textSize = 12f
                }
                simplePane.addView(tvType)
                val typeRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4f * dp).toInt(); bottomMargin = (8f * dp).toInt() }
                }
                val btnTypeActivity = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply { setText(R.string.autoclick_intent_type_activity) }
                val btnTypeBroadcast = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply { setText(R.string.autoclick_intent_type_broadcast) }
                typeRow.addView(btnTypeActivity, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6f * dp).toInt()
                })
                typeRow.addView(btnTypeBroadcast, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                simplePane.addView(typeRow)

                val (tilAction, etAction) = addFieldWithLayout(
                    simplePane,
                    getString(R.string.autoclick_intent_action_required_hint),
                    act.action
                )
                val initialComp = if (act.packageName.isNotBlank() && act.className.isNotBlank()) {
                    "${act.packageName}/${act.className}"
                } else {
                    act.packageName
                }
                val (tilComp, etComp) = addFieldWithLayout(
                    simplePane,
                    getString(R.string.autoclick_intent_component_hint),
                    initialComp
                )
                val btnPickApp = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    setText(R.string.autoclick_intent_component_pick)
                }
                simplePane.addView(btnPickApp)

                fun syncIntentTypeUi() {
                    styleSegmentedButton(btnTypeActivity, !isBroadcastMode)
                    styleSegmentedButton(btnTypeBroadcast, isBroadcastMode)
                    btnPickApp.visibility = if (!isBroadcastMode) View.VISIBLE else View.GONE
                    if (isBroadcastMode) tilComp.error = null
                }
                syncIntentTypeUi()
                btnTypeActivity.setOnClickListener { isBroadcastMode = false; syncIntentTypeUi() }
                btnTypeBroadcast.setOnClickListener { isBroadcastMode = true; syncIntentTypeUi() }
                btnPickApp.setOnClickListener {
                    showLauncherActivityPickerDialog { pkg, cls ->
                        tilComp.error = null
                        etComp.setText("$pkg/$cls")
                        if (etAction.text.isNullOrBlank()) {
                            etAction.setText(Intent.ACTION_MAIN)
                            tilAction.error = null
                        }
                    }
                }

                // Advanced tab
                val (_, etFlags) = addFieldWithLayout(
                    advancedPane,
                    getString(R.string.autoclick_intent_flags_hint),
                    act.flags.toString(),
                    numeric = true
                )
                val btnPickFlags = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    setText(R.string.autoclick_intent_flags_pick)
                    setOnClickListener {
                        val currentFlags = etFlags.text?.toString()?.toIntOrNull() ?: 0
                        showIntentFlagsPickerDialog(currentFlags) { nextFlags ->
                            etFlags.setText(nextFlags.toString())
                        }
                    }
                }
                advancedPane.addView(btnPickFlags)

                val extrasMap = LinkedHashMap<String, String>(act.extras)
                val tvExtrasHeader = MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                    setTextColor(ctx.getColor(R.color.md_theme_onSurface))
                    textSize = 13f
                    setPadding(0, (8f * dp).toInt(), 0, (4f * dp).toInt())
                }
                advancedPane.addView(tvExtrasHeader)
                val extrasContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                advancedPane.addView(extrasContainer)

                fun renderExtrasList() {
                    tvExtrasHeader.text = getString(R.string.autoclick_intent_extras_label, extrasMap.size)
                    extrasContainer.removeAllViews()
                    if (extrasMap.isEmpty()) {
                        extrasContainer.addView(
                            MaterialTextView(ctx).apply {
                                setText(R.string.autoclick_intent_extras_empty)
                                setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                                textSize = 12f
                                setPadding(0, (4f * dp).toInt(), 0, (6f * dp).toInt())
                            }
                        )
                    } else {
                        extrasMap.entries.toList().forEach { (k, v) ->
                            val row = LinearLayout(ctx).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setBackgroundResource(R.drawable.bg_glass_tile)
                                setPadding((10f * dp).toInt(), (6f * dp).toInt(), (6f * dp).toInt(), (6f * dp).toInt())
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = (4f * dp).toInt() }
                            }
                            row.addView(
                                MaterialTextView(ctx).apply {
                                    text = "$k = $v"
                                    setTextColor(ctx.getColor(R.color.md_theme_onSurface))
                                    textSize = 13f
                                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                                }
                            )
                            row.addView(
                                MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                                    text = "✕"
                                    minWidth = 0
                                    minimumWidth = (40f * dp).toInt()
                                    insetTop = 0
                                    insetBottom = 0
                                    setPadding(0, 0, 0, 0)
                                    setOnClickListener {
                                        extrasMap.remove(k)
                                        renderExtrasList()
                                    }
                                },
                                LinearLayout.LayoutParams((40f * dp).toInt(), (32f * dp).toInt())
                            )
                            extrasContainer.addView(row)
                        }
                    }
                }
                renderExtrasList()

                val btnAddExtra = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    setText(R.string.autoclick_intent_extras_add)
                    setOnClickListener {
                        val exContainer = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(pad, pad / 2, pad, 0)
                        }
                        val (tilK, etK) = addFieldWithLayout(exContainer, getString(R.string.autoclick_intent_extra_key_hint), "")
                        val (_, etV) = addFieldWithLayout(exContainer, getString(R.string.autoclick_intent_extra_val_hint), "")
                        val exDlg = MaterialAlertDialogBuilder(ctx)
                            .setTitle(R.string.autoclick_intent_extras_add)
                            .setView(exContainer)
                            .setPositiveButton(android.R.string.ok, null)
                            .setNegativeButton(android.R.string.cancel, null)
                            .create()
                        exDlg.setOnShowListener {
                            exDlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                val key = etK.text?.toString()?.trim().orEmpty()
                                if (key.isEmpty()) {
                                    tilK.error = getString(R.string.autoclick_field_required)
                                    return@setOnClickListener
                                }
                                extrasMap[key] = etV.text?.toString().orEmpty()
                                renderExtrasList()
                                exDlg.dismiss()
                            }
                        }
                        exDlg.show()
                    }
                }
                advancedPane.addView(btnAddExtra)

                // Simple / Advanced tabs at bottom
                val tabsRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (10f * dp).toInt() }
                }
                val btnTabSimple = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply { setText(R.string.autoclick_intent_tab_simple) }
                val btnTabAdvanced = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    .apply { setText(R.string.autoclick_intent_tab_advanced) }
                tabsRow.addView(btnTabSimple, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6f * dp).toInt()
                })
                tabsRow.addView(btnTabAdvanced, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                container.addView(tabsRow)

                var showingAdvanced = false
                fun syncTab() {
                    simplePane.visibility = if (!showingAdvanced) View.VISIBLE else View.GONE
                    advancedPane.visibility = if (showingAdvanced) View.VISIBLE else View.GONE
                    styleSegmentedButton(btnTabSimple, !showingAdvanced)
                    styleSegmentedButton(btnTabAdvanced, showingAdvanced)
                }
                syncTab()
                btnTabSimple.setOnClickListener { showingAdvanced = false; syncTab() }
                btnTabAdvanced.setOnClickListener { showingAdvanced = true; syncTab() }

                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_intent)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()

                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val actionStr = etAction.text?.toString()?.trim().orEmpty()
                        if (actionStr.isEmpty()) {
                            tilAction.error = getString(R.string.autoclick_field_required)
                            showingAdvanced = false
                            syncTab()
                            return@setOnClickListener
                        }
                        tilAction.error = null

                        val compRaw = etComp.text?.toString()?.trim().orEmpty()
                        val parts = compRaw.split('/', limit = 2)
                        val pkg = parts.getOrNull(0)?.trim().orEmpty()
                        val cls = parts.getOrNull(1)?.trim().orEmpty()
                        if (!isBroadcastMode && (pkg.isEmpty() || cls.isEmpty())) {
                            tilComp.error = getString(R.string.autoclick_field_required)
                            showingAdvanced = false
                            syncTab()
                            return@setOnClickListener
                        }
                        tilComp.error = null

                        replaceAction(
                            act.copy(
                                name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                                action = actionStr,
                                packageName = pkg,
                                className = cls,
                                isBroadcast = isBroadcastMode,
                                flags = etFlags.text?.toString()?.toIntOrNull() ?: 0,
                                extras = LinkedHashMap(extrasMap)
                            )
                        )
                        dialog.dismiss()
                    }
                }
                dialog.show()
            }

            is SmartAction.WriteTextAction -> {
                val etName = addField(getString(R.string.autoclick_field_name), act.name)
                val (_, etText) = addFieldWithLayout(
                    container,
                    getString(R.string.autoclick_write_text_field_hint),
                    act.text,
                    singleLine = false
                )
                val btnInsertCounter = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(R.string.autoclick_write_text_pick_counter)
                    setOnClickListener {
                        showCounterPickerDialog { picked ->
                            val placeholder = "{$picked}"
                            val cur = etText.selectionStart.takeIf { it >= 0 } ?: (etText.text?.length ?: 0)
                            etText.text?.insert(cur, placeholder)
                        }
                    }
                }
                container.addView(btnInsertCounter)

                val swValidate = MaterialSwitch(ctx).apply {
                    setText(R.string.autoclick_write_text_validate_title)
                    isChecked = act.validateInput
                }
                container.addView(swValidate)

                container.addView(
                    MaterialTextView(ctx).apply {
                        setText(R.string.autoclick_write_text_validate_sub)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding(0, 0, 0, (8f * dp).toInt())
                    }
                )
                container.addView(
                    MaterialTextView(ctx).apply {
                        setText(R.string.autoclick_write_text_guidance)
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding((10f * dp).toInt(), (8f * dp).toInt(), (10f * dp).toInt(), (8f * dp).toInt())
                    }
                )

                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_write_text)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        replaceAction(
                            act.copy(
                                name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                                text = etText.text?.toString().orEmpty(),
                                validateInput = swValidate.isChecked
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            is SmartAction.SystemAction -> {
                val etName = addField(getString(R.string.autoclick_field_name), act.name)
                container.addView(
                    MaterialTextView(ctx).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        setText(R.string.autoclick_system_type_label)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                    }
                )
                val rgSys = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
                val options = listOf(
                    SystemActionType.BACK to R.string.autoclick_system_type_back,
                    SystemActionType.HOME to R.string.autoclick_system_type_home,
                    SystemActionType.RECENT_APPS to R.string.autoclick_system_type_recents
                )
                val radios = options.map { (type, labelRes) ->
                    RadioButton(ctx).apply {
                        id = View.generateViewId()
                        setText(labelRes)
                        tag = type
                        isChecked = type == act.type
                    }.also { rgSys.addView(it) }
                }
                container.addView(rgSys)

                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_system)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val picked = radios.firstOrNull { it.id == rgSys.checkedRadioButtonId }
                            ?.tag as? SystemActionType ?: act.type
                        replaceAction(
                            act.copy(
                                name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                                type = picked
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }

            is SmartAction.NotificationAction -> {
                val etName = addField(getString(R.string.autoclick_field_name), act.name)
                container.addView(
                    MaterialTextView(ctx).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        text = "${getString(R.string.autoclick_notif_type_label)}: ${getString(R.string.autoclick_notif_type_text)}"
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding(0, (4f * dp).toInt(), 0, (6f * dp).toInt())
                    }
                )
                val (_, etMsg) = addFieldWithLayout(
                    container,
                    getString(R.string.autoclick_notif_content_hint),
                    act.message,
                    singleLine = false
                )
                val btnInsertCounter = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(R.string.autoclick_write_text_pick_counter)
                    setOnClickListener {
                        showCounterPickerDialog { picked ->
                            val placeholder = "{$picked}"
                            val cur = etMsg.selectionStart.takeIf { it >= 0 } ?: (etMsg.text?.length ?: 0)
                            etMsg.text?.insert(cur, placeholder)
                        }
                    }
                }
                container.addView(btnInsertCounter)

                container.addView(
                    MaterialTextView(ctx).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        setText(R.string.autoclick_notif_importance_label)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding(0, (6f * dp).toInt(), 0, (2f * dp).toInt())
                    }
                )
                val rgImp = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
                val impOptions = listOf(
                    SmartNotificationImportance.LOW to R.string.autoclick_notif_imp_low,
                    SmartNotificationImportance.DEFAULT to R.string.autoclick_notif_imp_normal,
                    SmartNotificationImportance.HIGH to R.string.autoclick_notif_imp_high
                )
                val impRadios = impOptions.map { (imp, labelRes) ->
                    RadioButton(ctx).apply {
                        id = View.generateViewId()
                        setText(labelRes)
                        tag = imp
                        isChecked = imp == act.importance
                    }.also { rgImp.addView(it) }
                }
                container.addView(rgImp)

                val btnOpenSettings = MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(R.string.autoclick_notif_open_settings)
                    setOnClickListener { AutoClickPermissions.openNotificationSettings(ctx) }
                }
                container.addView(btnOpenSettings)

                container.addView(
                    MaterialTextView(ctx).apply {
                        setText(R.string.autoclick_notif_os_note)
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding((10f * dp).toInt(), (8f * dp).toInt(), (10f * dp).toInt(), (8f * dp).toInt())
                    }
                )

                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.autoclick_act_notification)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val pickedImp = impRadios.firstOrNull { it.id == rgImp.checkedRadioButtonId }
                            ?.tag as? SmartNotificationImportance ?: act.importance
                        replaceAction(
                            act.copy(
                                name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                                messageType = SmartNotificationMessageType.TEXT,
                                message = etMsg.text?.toString().orEmpty(),
                                importance = pickedImp
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun showCounterPickerDialog(onPicked: (String) -> Unit) {
        if (!isAdded) return
        val ctx = requireActivity()
        val dp = resources.displayMetrics.density
        val pad = (16f * dp).toInt()
        val allNames = SmartScenarioCounters.extractCounterNames(scenario)

        if (allNames.isEmpty()) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.autoclick_counter_picker_title)
                .setMessage(R.string.autoclick_counter_picker_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val tilSearch = TextInputLayout(ctx).apply {
            hint = getString(R.string.autoclick_counter_picker_search)
        }
        val etSearch = TextInputEditText(ctx).apply { isSingleLine = true }
        tilSearch.addView(etSearch)
        root.addView(tilSearch)

        val scroll = ScrollView(ctx)
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8f * dp).toInt(), 0, (8f * dp).toInt())
        }
        scroll.addView(list)
        root.addView(scroll)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.autoclick_counter_picker_title)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun renderList(query: String) {
            list.removeAllViews()
            val q = query.trim().lowercase()
            val filtered = allNames.filter { q.isEmpty() || it.lowercase().contains(q) }
            filtered.forEach { name ->
                val tv = MaterialTextView(ctx).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                    text = name
                    setBackgroundResource(R.drawable.bg_glass_tile)
                    setTextColor(ctx.getColor(R.color.md_theme_onSurface))
                    textSize = 14f
                    setPadding((12f * dp).toInt(), (10f * dp).toInt(), (12f * dp).toInt(), (10f * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (4f * dp).toInt() }
                    setOnClickListener {
                        dialog.dismiss()
                        onPicked(name)
                    }
                }
                list.addView(tv)
            }
        }
        renderList("")
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { renderList(s?.toString().orEmpty()) }
        })
        dialog.show()
    }

    private fun showLauncherActivityPickerDialog(onPicked: (String, String) -> Unit) {
        if (!isAdded) return
        val ctx = requireActivity()
        val pm = ctx.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
            .sortedBy { it.loadLabel(pm).toString().lowercase() }

        if (resolved.isEmpty()) return
        val labels = resolved.map { info ->
            val appName = info.loadLabel(pm).toString()
            val pkg = info.activityInfo.packageName
            val cls = info.activityInfo.name
            "$appName\n$pkg/$cls"
        }.toTypedArray()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.autoclick_intent_component_picker_title)
            .setItems(labels) { _, which ->
                val info = resolved[which].activityInfo
                onPicked(info.packageName, info.name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showIntentFlagsPickerDialog(currentFlags: Int, onPicked: (Int) -> Unit) {
        if (!isAdded) return
        val ctx = requireActivity()
        val flagEntries = listOf(
            "FLAG_ACTIVITY_NEW_TASK" to Intent.FLAG_ACTIVITY_NEW_TASK,
            "FLAG_ACTIVITY_CLEAR_TOP" to Intent.FLAG_ACTIVITY_CLEAR_TOP,
            "FLAG_ACTIVITY_SINGLE_TOP" to Intent.FLAG_ACTIVITY_SINGLE_TOP,
            "FLAG_ACTIVITY_CLEAR_TASK" to Intent.FLAG_ACTIVITY_CLEAR_TASK,
            "FLAG_ACTIVITY_NO_HISTORY" to Intent.FLAG_ACTIVITY_NO_HISTORY,
            "FLAG_ACTIVITY_NO_ANIMATION" to Intent.FLAG_ACTIVITY_NO_ANIMATION,
            "FLAG_ACTIVITY_REORDER_TO_FRONT" to Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            "FLAG_RECEIVER_FOREGROUND" to Intent.FLAG_RECEIVER_FOREGROUND,
            "FLAG_INCLUDE_STOPPED_PACKAGES" to Intent.FLAG_INCLUDE_STOPPED_PACKAGES
        )
        val names = flagEntries.map { it.first }.toTypedArray()
        val checked = BooleanArray(flagEntries.size) { idx ->
            (currentFlags and flagEntries[idx].second) == flagEntries[idx].second
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.autoclick_intent_flags_picker_title)
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                var result = 0
                flagEntries.forEachIndexed { idx, (_, flagVal) ->
                    if (checked[idx]) result = result or flagVal
                }
                onPicked(result)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun replaceCondition(updated: SmartCondition) {
        val ev = saveEventFields() ?: return
        persistEvent(ev.copy(conditions = ev.conditions.map { if (it.id == updated.id) updated else it }))
    }

    private fun replaceAction(updated: SmartAction) {
        val ev = saveEventFields() ?: return
        persistEvent(ev.copy(actions = ev.actions.map { if (it.id == updated.id) updated else it }))
    }

    private fun showPermissionsDialog() {
        if (!isAdded) return
        permissionDialog?.dismiss()
        permissionDialog = AutoClickPermissionDialog(requireActivity()).apply { show() }
    }

    override fun onDestroyView() {
        permissionDialog?.dismiss()
        permissionDialog = null
        _binding?.rvEventConditions?.adapter = null
        _binding?.rvEventActions?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
