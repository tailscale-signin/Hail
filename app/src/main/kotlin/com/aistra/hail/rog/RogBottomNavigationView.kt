package com.aistra.hail.rog

import android.content.Context
import android.util.AttributeSet
import com.google.android.material.bottomnavigation.BottomNavigationView

/**
 * The standard menu still contains five items. Reserve a sixth slot on ASUS
 * only; the extra item is inserted after inflation by MainActivity.
 */
class RogBottomNavigationView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : BottomNavigationView(context, attrs) {
    override fun getMaxItemCount(): Int = if (RogDevice.isAsus) 6 else super.getMaxItemCount()
}
