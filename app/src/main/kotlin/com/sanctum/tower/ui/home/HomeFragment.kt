package com.sanctum.tower.ui.home

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.HailData.tags
import com.sanctum.tower.databinding.FragmentHomeBinding
import com.sanctum.tower.extensions.applyDefaultInsetter
import com.sanctum.tower.extensions.isLandscape
import com.sanctum.tower.extensions.isRtl
import com.sanctum.tower.extensions.paddingRelative
import com.sanctum.tower.ui.main.MainFragment
import com.google.android.material.tabs.TabLayoutMediator

class HomeFragment : MainFragment() {
    var multiselect: Boolean = false
    val selectedList: MutableList<AppInfo> = mutableListOf()
    private var _binding: FragmentHomeBinding? = null
    val binding get() = _binding!!
    val bindingOrNull: FragmentHomeBinding? get() = _binding

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val b = FragmentHomeBinding.inflate(inflater, container, false)
        _binding = b
        if (tags.size == 1) b.tabs.isVisible = false
        b.pager.adapter = HomeAdapter(this)
        TabLayoutMediator(b.tabs, b.pager) { tab, position ->
            tab.text = tags[position].first
        }.attach()
        b.tabs.applyDefaultInsetter { paddingRelative(isRtl, start = !activity.isLandscape, end = true) }
        return b.root
    }

    override fun onDestroyView() {
        multiselect = false
        selectedList.clear()
        super.onDestroyView()
        _binding = null
    }
}