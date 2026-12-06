package com.sanctum.tower.autoclick.ui

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.navigation.fragment.findNavController
import com.google.android.material.textview.MaterialTextView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.SmartScenarioCounters
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.databinding.FragmentAutoclickCountersBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment

class SmartCountersFragment : MainFragment() {

    private var _binding: FragmentAutoclickCountersBinding? = null
    private val binding get() = _binding!!

    private var scenarioId: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutoclickCountersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.countersRoot.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, bottom = isLandscape)
        }
        binding.countersRoot.applyBottomDockPadding()
        scenarioId = arguments?.getString("scenarioId").orEmpty()
        renderCounters()
    }

    override fun onResume() {
        super.onResume()
        renderCounters()
    }

    private fun renderCounters() {
        val b = _binding ?: return
        val sc = AutoClickRepository.getByIdOrDraft(scenarioId, requireContext())
            as? AutoClickScenario.SmartScenario
        if (sc == null) {
            if (isAdded) findNavController().popBackStack()
            return
        }

        val counters = SmartScenarioCounters.extractCounters(sc)
        b.cardCountersEmpty.isVisible = counters.isEmpty()
        b.containerCountersList.isVisible = counters.isNotEmpty()
        b.containerCountersList.removeAllViews()

        if (counters.isEmpty()) return

        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        counters.forEach { counterRef ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_glass_card)
                setPadding((14f * dp).toInt(), (12f * dp).toInt(), (14f * dp).toInt(), (12f * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8f * dp).toInt() }
                isClickable = true
                isFocusable = true
            }

            val icon = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_outline_format_list_numbered)
                setColorFilter(ctx.getColor(R.color.color_sanctum_halo))
                layoutParams = LinearLayout.LayoutParams((22f * dp).toInt(), (22f * dp).toInt())
                    .apply { marginEnd = (12f * dp).toInt() }
            }
            card.addView(icon)

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvName = MaterialTextView(ctx).apply {
                text = counterRef.counterName
                setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                setTextColor(ctx.getColor(R.color.md_theme_onSurface))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            col.addView(tvName)

            val eventNames = counterRef.usages.map { it.eventName }.distinct().joinToString(", ")
            val tvMeta = MaterialTextView(ctx).apply {
                text = getString(
                    R.string.autoclick_counters_usage_meta,
                    counterRef.usages.size,
                    eventNames
                )
                setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
            }
            col.addView(tvMeta)

            val firstSite = counterRef.usages.firstOrNull()
            if (firstSite != null) {
                val tvFirst = MaterialTextView(ctx).apply {
                    text = firstSite.summary
                    setTextAppearance(R.style.TextAppearance_SanctumTower_BodySmall)
                    setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                }
                col.addView(tvFirst)
            }

            card.addView(col)
            card.setOnClickListener {
                val site = counterRef.usages.firstOrNull() ?: return@setOnClickListener
                findNavController().navigate(
                    R.id.nav_autoclick_event,
                    bundleOf(
                        "scenarioId" to sc.id,
                        "eventId" to site.eventId,
                        "openConditionId" to site.conditionId,
                        "openActionId" to site.actionId
                    )
                )
            }
            b.containerCountersList.addView(card)
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
