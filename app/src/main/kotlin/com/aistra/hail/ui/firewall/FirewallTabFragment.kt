package com.aistra.hail.ui.firewall

import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.setPadding
import androidx.fragment.app.Fragment
import com.aistra.hail.R

/** A real in-app destination; older Android versions can still use Hail's freeze controls. */
class FirewallTabFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        FrameLayout(requireContext()).apply {
            id = R.id.firewall_fragment_container
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                addView(TextView(context).apply {
                    text = getString(R.string.firewall_android_requirement)
                    gravity = Gravity.CENTER
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                    setPadding((24 * resources.displayMetrics.density).toInt())
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            childFragmentManager.findFragmentById(R.id.firewall_fragment_container) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.firewall_fragment_container, com.aistra.hail.firewall.ui.FirewallFragment())
                .commit()
        }
    }
}
