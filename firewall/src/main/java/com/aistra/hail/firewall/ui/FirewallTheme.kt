package com.aistra.hail.firewall.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.view.ContextThemeWrapper
import com.aistra.hail.firewall.R
import com.google.android.material.color.DynamicColors
import java.util.Locale

/** Appearance belongs to Firewall; it never changes Hail's process-wide night mode or locales. */
object FirewallTheme {
    const val KEY_LOCALE = "appearance_locale"
    private var hostTheme = 0
    private class ScopedThemeContext(base: Context, theme: Int, val hostActivity: Activity?) : ContextThemeWrapper(base, theme)

    data class Appearance(
        val font: String,
        val dynamic: Boolean,
        val amoled: Boolean,
        val monochrome: Boolean,
        val nightMode: Int,
        val locale: String
    )

    fun initialize(hostThemeResource: Int) { hostTheme = hostThemeResource }

    fun appearance(context: Context): Appearance = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).let {
        Appearance(
            font = it.getString(MainActivity.KEY_SELECTED_FONT, "default") ?: "default",
            dynamic = it.getBoolean(MainActivity.KEY_USE_DYNAMIC_COLOR, false),
            amoled = it.getBoolean(MainActivity.KEY_USE_AMOLED_BLACK, false),
            monochrome = it.getBoolean(MainActivity.KEY_USE_MONOCHROME, false),
            nightMode = it.getInt(MainActivity.KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_UNSPECIFIED),
            locale = it.getString(KEY_LOCALE, "") ?: ""
        )
    }

    fun resolvedNightMode(appearance: Appearance): Int = when (appearance.nightMode) {
        AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.MODE_NIGHT_NO -> appearance.nightMode
        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM -> if (
            Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        else -> AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
    }

    fun configuredContext(base: Context, appearance: Appearance = appearance(base)): Context {
        if (appearance.locale.isEmpty() && resolvedNightMode(appearance) == AppCompatDelegate.MODE_NIGHT_UNSPECIFIED) return base
        val configuration = Configuration(base.resources.configuration)
        when (resolvedNightMode(appearance)) {
            AppCompatDelegate.MODE_NIGHT_YES -> configuration.uiMode =
                (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            AppCompatDelegate.MODE_NIGHT_NO -> configuration.uiMode =
                (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        }
        if (appearance.locale.isNotEmpty()) configuration.setLocales(LocaleList(Locale.forLanguageTag(appearance.locale)))
        return base.createConfigurationContext(configuration)
    }

    fun themeResource(appearance: Appearance): Int =
        if (hostTheme != 0 && appearance.nightMode == AppCompatDelegate.MODE_NIGHT_UNSPECIFIED) hostTheme
        else R.style.HailFirewall_Theme_ShizuWall

    fun isAmoled(context: Context, appearance: Appearance = appearance(context)): Boolean = appearance.amoled &&
        (configuredContext(context, appearance).resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun applyOverlays(context: Context, appearance: Appearance = appearance(context)) {
        context.theme.applyStyle(R.style.HailFirewall_ThemeOverlay_HailFirewall_Widgets, true)
        if (appearance.font == "ndot") context.theme.applyStyle(R.style.HailFirewall_ThemeOverlay_HailFirewall_Ndot, true)
        if (isAmoled(context, appearance)) context.theme.applyStyle(R.style.HailFirewall_ThemeOverlay_HailFirewall_Amoled, true)
        if (appearance.monochrome) context.theme.applyStyle(R.style.HailFirewall_ThemeOverlay_ShizuWall_Monochrome, true)
    }

    fun wrap(base: Context): Context {
        val appearance = appearance(base)
        val configured = configuredContext(base, appearance)
        var context: Context = ScopedThemeContext(configured, themeResource(appearance), activity(base))
        if (appearance.dynamic && !appearance.monochrome) context = DynamicColors.wrapContextIfAvailable(context)
        applyOverlays(context, appearance)
        return context
    }

    fun activity(context: Context): Activity? {
        var current = context
        val visited = mutableSetOf<Context>()
        while (visited.add(current)) {
            if (current is Activity) return current
            if (current is ScopedThemeContext && current.hostActivity != null) return current.hostActivity
            current = (current as? ContextWrapper)?.baseContext ?: return null
        }
        return null
    }
}
