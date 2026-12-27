package com.aistra.hail.ui.home

import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.aistra.hail.app.HailData.tags

class HomeAdapter(fragment: HomeFragment) : FragmentStateAdapter(fragment) {
    override fun getItemCount(): Int = tags.size

    // A tag can move after another is removed. Never bind a retained page to a neighbour.
    override fun getItemId(position: Int) = tags[position].second.toLong() and 0xffffffffL
    override fun containsItem(itemId: Long) = tags.indices.any { getItemId(it) == itemId }

    override fun createFragment(position: Int): Fragment = PagerFragment().apply {
        arguments = Bundle().apply { putInt(TAG_ID, tags[position].second) }
    }

    companion object {
        const val TAG_ID = "home.tag.id"
    }
}
