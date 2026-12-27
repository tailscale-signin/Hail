package com.aistra.hail.ui.main

import android.view.Menu
import androidx.navigation.fragment.FragmentNavigator
import androidx.navigation.fragment.NavHostFragment
import com.aistra.hail.BuildConfig
import com.aistra.hail.R
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.utils.ShizukuConnection

/** No recording, settings reads from other apps, RPCs, selection changes or package names.
 * A route exists only if its graph entry names the intended Fragment. A held screen must also
 * match the active child instance, not just the menu item requested by the user.
 */
internal object PreviewObservation {
    private data class Route(val id: Int, val token: String, val type: Class<*>)
    private val routes = listOf(
        Route(R.id.nav_home, "home", com.aistra.hail.ui.home.HomeFragment::class.java),
        Route(R.id.nav_apps, "apps", com.aistra.hail.ui.apps.AppsFragment::class.java),
        Route(R.id.nav_firewall, "firewall", com.aistra.hail.ui.firewall.FirewallTabFragment::class.java),
        Route(R.id.nav_settings, "settings", com.aistra.hail.ui.settings.SettingsFragment::class.java),
        Route(R.id.nav_privacy, "privacy", com.aistra.hail.ui.privacy.PrivacyShieldFragment::class.java),
        Route(R.id.nav_asus_rog, "rog", com.aistra.hail.rog.RogFragment::class.java),
        Route(R.id.nav_about, "about", com.aistra.hail.ui.about.AboutFragment::class.java)
    )

    fun sample(host: NavHostFragment, menu: Menu): String {
        val nav = host.navController
        val graphMatches = routes.count {
            (nav.graph.findNode(it.id) as? FragmentNavigator.Destination)?.className == it.type.name
        }
        val tabs = routes.filter { it.id != R.id.nav_about && (it.id != R.id.nav_asus_rog || RogDevice.isAsus) }
        val enabled = tabs.count { menu.findItem(it.id)?.let { item -> item.isVisible && item.isEnabled } == true }
        val current = routes.firstOrNull { nav.currentDestination?.id == it.id }
        val actual = host.childFragmentManager.primaryNavigationFragment
        val bound = current != null && current.type.isInstance(actual) && actual?.view?.isShown == true &&
            (current.id == R.id.nav_about || menu.findItem(current.id)?.isChecked == true)
        return "HAIL_PREVIEW_V1 id=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_NAME}" +
            " tab=${current?.token ?: "unknown"} graph=$graphMatches/${routes.size} tabs=$enabled/${tabs.size}" +
            " bound=$bound resumed=${actual?.isResumed == true} shizuku=${ShizukuConnection.state.value.status.name}"
    }
}
