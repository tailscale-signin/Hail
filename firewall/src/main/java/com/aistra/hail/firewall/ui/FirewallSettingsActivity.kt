package com.aistra.hail.firewall.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.widget.NumberPicker
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.firewall.WorkingMode
import androidx.core.text.HtmlCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class FirewallSettingsActivity : BaseActivity() {

    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var switchSkipConfirm: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchSkipErrorDialog: androidx.appcompat.widget.SwitchCompat
    private lateinit var cardKeepErrorApps: com.google.android.material.card.MaterialCardView
    private lateinit var switchKeepErrorAppsSelected: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchRememberDeletedApps: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchAutoFirewallNewApps: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchShowSystemApps: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var switchShowOtherProfiles: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var cardShowSystemApps: com.google.android.material.card.MaterialCardView
    private lateinit var cardShowOtherProfiles: com.google.android.material.card.MaterialCardView
    private lateinit var tvAppVisibilityDisabledWarning: TextView
    private var suppressVisibilityListeners = false
    private lateinit var cardSkipConfirm: com.google.android.material.card.MaterialCardView
    private var suppressFirewallModeListener = false

    private lateinit var radioGroupFirewallMode: RadioGroup
    private lateinit var firewallModeProgress: View
    private val modeRadios = mapOf(
        R.id.hail_fw_radioModeDefault to FirewallMode.DEFAULT,
        R.id.hail_fw_radioModeAdaptive to FirewallMode.ADAPTIVE,
        R.id.hail_fw_radioModeScreenLock to FirewallMode.SCREEN_LOCK_MODE,
        R.id.hail_fw_radioModeSmartForeground to FirewallMode.SMART_FOREGROUND,
        R.id.hail_fw_radioModeFocusTracker to FirewallMode.FOCUS_TRACKER,
        R.id.hail_fw_radioModeWhitelist to FirewallMode.WHITELIST,
        R.id.hail_fw_radioModeHybrid to FirewallMode.HYBRID
    )
    private lateinit var cardScreenLockDelay: com.google.android.material.card.MaterialCardView
    private lateinit var tvScreenLockDelayValue: TextView
    private lateinit var rootView: ViewGroup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

        enableEdgeToEdge()
        setContentView(R.layout.hail_fw_activity_settings_firewall)

        rootView = findViewById(R.id.hail_fw_firewallSettingsRoot)
        val toolbar = findViewById<MaterialToolbar>(R.id.hail_fw_toolbar)
        setupSettingsChrome(R.id.hail_fw_firewallSettingsRoot, toolbar)

        findViewById<View>(R.id.hail_hybrid_settings).apply {
            visibility = if (com.aistra.hail.firewall.firewall.AsusFirewallBackend.isAsus) View.VISIBLE else View.GONE
            setOnClickListener { HybridFirewallActivity.open(this@FirewallSettingsActivity) }
        }
        initializeViews()
        loadSettings()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        val mode = FirewallUtils.firewallMode(sharedPreferences)
        updateFirewallModeUI(mode)
        setModeBusy(false)
        loadAppVisibilitySettings()
    }

    private fun initializeViews() {
        cardSkipConfirm = findViewById(R.id.hail_fw_cardSkipConfirm)
        switchSkipConfirm = findViewById(R.id.hail_fw_switchSkipConfirm)
        switchSkipErrorDialog = findViewById(R.id.hail_fw_switchSkipErrorDialog)
        cardKeepErrorApps = findViewById(R.id.hail_fw_cardKeepErrorApps)
        switchKeepErrorAppsSelected = findViewById(R.id.hail_fw_switchKeepErrorAppsSelected)
        switchRememberDeletedApps = findViewById(R.id.hail_fw_switchRememberDeletedApps)
        switchAutoFirewallNewApps = findViewById(R.id.hail_fw_switchAutoFirewallNewApps)
        switchShowSystemApps = findViewById(R.id.hail_fw_switchShowSystemApps)
        switchShowOtherProfiles = findViewById(R.id.hail_fw_switchShowOtherProfiles)
        cardShowSystemApps = findViewById(R.id.hail_fw_cardShowSystemApps)
        cardShowOtherProfiles = findViewById(R.id.hail_fw_cardShowOtherProfiles)
        tvAppVisibilityDisabledWarning = findViewById(R.id.hail_fw_tvAppVisibilityDisabledWarning)

        radioGroupFirewallMode = findViewById(R.id.hail_fw_radioGroupFirewallMode)
        firewallModeProgress = findViewById(R.id.hail_fw_firewallModeProgress)
        cardScreenLockDelay = findViewById(R.id.hail_fw_cardScreenLockDelay)
        tvScreenLockDelayValue = findViewById(R.id.hail_fw_tvScreenLockDelayValue)
    }

    private fun showFirewallModeDetailsDialog() {
        val modes = listOf(
            R.string.hail_fw_firewall_mode_default to R.string.hail_fw_firewall_mode_default_details,
            R.string.hail_fw_firewall_mode_adaptive to R.string.hail_fw_firewall_mode_adaptive_details,
            R.string.hail_fw_firewall_mode_whitelist to R.string.hail_fw_firewall_mode_whitelist_details,
            R.string.hail_fw_firewall_mode_screen_lock to R.string.hail_fw_firewall_mode_screen_lock_details,
            R.string.hail_fw_firewall_mode_smart_foreground to R.string.hail_fw_firewall_mode_smart_foreground_details,
            R.string.hail_fw_firewall_mode_hybrid to R.string.hail_fw_firewall_mode_hybrid_details,
            R.string.hail_fw_firewall_mode_focus_tracker to R.string.hail_fw_firewall_mode_focus_tracker_details
        )

        val html = buildString {
            modes.forEach { (titleRes, detailsRes) ->
                append("<b>").append(getString(titleRes)).append("</b><br>")
                append(getString(detailsRes)).append("<br><br>")
            }
            append("<i>").append(getString(R.string.hail_fw_firewall_mode_details_foreground_note)).append("</i>")
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hail_fw_firewall_mode_details_title)
            .setMessage(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun loadSettings() {
        switchSkipConfirm.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_SKIP_ENABLE_CONFIRM, false)
        switchSkipErrorDialog.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_SKIP_ERROR_DIALOG, false)
        switchKeepErrorAppsSelected.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_KEEP_ERROR_APPS_SELECTED, false)
        switchRememberDeletedApps.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_REMEMBER_DISABLED_APPS, true)
        switchAutoFirewallNewApps.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false)
        cardKeepErrorApps.visibility = if (switchSkipErrorDialog.isChecked) View.VISIBLE else View.GONE
        checkModeRadio(FirewallUtils.firewallMode(sharedPreferences))
    }

    private fun loadAppVisibilitySettings() {
        val isFirewallEnabled = sharedPreferences.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)

        suppressVisibilityListeners = true
        switchShowSystemApps.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false)
        switchShowOtherProfiles.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_SHOW_OTHER_PROFILES, false)
        suppressVisibilityListeners = false

        switchShowSystemApps.isEnabled = !isFirewallEnabled
        switchShowOtherProfiles.isEnabled = !isFirewallEnabled
        cardShowSystemApps.alpha = if (isFirewallEnabled) 0.5f else 1f
        cardShowOtherProfiles.alpha = if (isFirewallEnabled) 0.5f else 1f
        tvAppVisibilityDisabledWarning.visibility = if (isFirewallEnabled) View.VISIBLE else View.GONE
    }

    private fun selectedKeys(): Set<String> =
        sharedPreferences.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()) ?: emptySet()

    private fun dropSelectionKeys(keys: Set<String>) {
        com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
            com.aistra.hail.firewall.utils.TimedFirewallPauses.cancelForExplicitEdit(this, keys)
            val remaining = selectedKeys() - keys
            val modes = try {
                JSONObject(sharedPreferences.getString(MainActivity.KEY_APP_MODES, "{}") ?: "{}")
            } catch (e: Exception) {
                JSONObject()
            }
            keys.forEach { modes.remove(it) }

            sharedPreferences.edit()
                .putStringSet(MainActivity.KEY_SELECTED_APPS, remaining)
                .putInt(MainActivity.KEY_SELECTED_COUNT, remaining.size)
                .putString(MainActivity.KEY_APP_MODES, modes.toString())
                .apply()
        }
    }

    private fun selectedSystemAppKeys(): Set<String> = selectedKeys().filterTo(mutableSetOf()) { key ->
        val flags = runCatching { packageManager.getApplicationInfo(AppKey.packageOf(key), 0).flags }.getOrDefault(0)
        (flags and ApplicationInfo.FLAG_SYSTEM) != 0
    }

    private fun setVisibilityPreference(key: String, value: Boolean) {
        sharedPreferences.edit().putBoolean(key, value).apply()
        setResult(RESULT_OK)
        FirewallUtils.reapply(this, sharedPreferences)
    }

    private fun bindVisibilitySwitch(
        switch: com.google.android.material.materialswitch.MaterialSwitch,
        key: String,
        titleRes: Int,
        messageRes: Int,
        selected: () -> Set<String>
    ) = switch.setOnCheckedChangeListener { _, isChecked ->
        if (suppressVisibilityListeners) return@setOnCheckedChangeListener
        val keys = if (isChecked) emptySet() else selected()
        if (keys.isEmpty()) {
            setVisibilityPreference(key, isChecked)
            return@setOnCheckedChangeListener
        }
        var confirmed = false
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                confirmed = true
                dropSelectionKeys(keys)
                setVisibilityPreference(key, false)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener {
                if (!confirmed) {
                    suppressVisibilityListeners = true
                    switch.isChecked = true
                    suppressVisibilityListeners = false
                }
            }
            .show()
    }

    private fun commitFirewallMode(oldMode: FirewallMode, newMode: FirewallMode) {
        sharedPreferences.edit().putString(MainActivity.KEY_FIREWALL_MODE, newMode.name).apply()
        setResult(RESULT_OK)
        if (ManualFirewallState.intent(sharedPreferences) && FirewallUtils.loadFirewallEnabled(sharedPreferences)) {
            setModeBusy(true)
            CoroutineScope(Dispatchers.IO).launch {
                val ok = FirewallUtils.toggle(applicationContext, sharedPreferences, true, onlyIfRequested = true)
                if (!ok) {
                    sharedPreferences.edit().putString(MainActivity.KEY_FIREWALL_MODE, oldMode.name).apply()
                    FirewallUtils.toggle(applicationContext, sharedPreferences, true, onlyIfRequested = true)
                }
                withContext(Dispatchers.Main) {
                    if (isDestroyed) return@withContext
                    setModeBusy(false)
                    if (!ok) {
                        checkModeRadio(oldMode)
                        updateFirewallModeUI(oldMode)
                    }
                }
            }
        }

        TransitionManager.beginDelayedTransition(rootView, AutoTransition())
        updateFirewallModeUI(newMode)

        if (newMode == FirewallMode.WHITELIST) {
            showWhitelistInfoDialog()
        }
    }

    private fun setModeBusy(busy: Boolean) {
        radioGroupFirewallMode.alpha = if (busy) 0.5f else 1f
        radioGroupFirewallMode.children.forEach {
            it.isEnabled = !busy
            it.alpha = 1f
        }
        firewallModeProgress.isVisible = busy
    }

    private fun checkModeRadio(mode: FirewallMode) {
        suppressFirewallModeListener = true
        radioGroupFirewallMode.check(modeRadios.entries.first { it.value == mode }.key)
        suppressFirewallModeListener = false
    }

    private fun updateFirewallModeUI(mode: FirewallMode) {
        val showSkipConfirm = mode == FirewallMode.DEFAULT
        cardSkipConfirm.visibility = if (showSkipConfirm) View.VISIBLE else View.GONE

        cardScreenLockDelay.visibility = if (mode.watchesScreenLock()) View.VISIBLE else View.GONE
        if (mode.watchesScreenLock()) {
            updateScreenLockDelaySummary()
        }


    }

    private fun setupListeners() {
        findViewById<View>(R.id.hail_fw_btnFirewallModeDetails).setOnClickListener { showFirewallModeDetailsDialog() }

        radioGroupFirewallMode.setOnCheckedChangeListener { _, checkedId ->
            if (suppressFirewallModeListener) return@setOnCheckedChangeListener
            val newMode = modeRadios[checkedId] ?: return@setOnCheckedChangeListener
            val oldMode = FirewallUtils.firewallMode(sharedPreferences)
            val enabled = FirewallUtils.loadFirewallEnabled(sharedPreferences)
            val locked = enabled && !FirewallTargets.canSwitchWhileEnabled(newMode, FirewallUtils.loadSelectedApps(this, sharedPreferences).isNotEmpty())
            if (locked) Toast.makeText(this, R.string.hail_fw_no_apps_selected, Toast.LENGTH_LONG).show()
            if (enabled && !locked && WorkingMode.of(this) == WorkingMode.ROOT) {
                setModeBusy(true)
                lifecycleScope.launch {
                    val ready = withContext(Dispatchers.IO) {
                        FirewallUtils.checkBackendReady(applicationContext, showToast = false)
                    }
                    setModeBusy(false)
                    val current = FirewallUtils.firewallMode(sharedPreferences)
                    if (!ready || current != oldMode || WorkingMode.of(this@FirewallSettingsActivity) != WorkingMode.ROOT ||
                        !FirewallUtils.loadFirewallEnabled(sharedPreferences) ||
                        !FirewallTargets.canSwitchWhileEnabled(newMode,
                            FirewallUtils.loadSelectedApps(this@FirewallSettingsActivity, sharedPreferences).isNotEmpty())) {
                        checkModeRadio(current)
                        if (!ready) Toast.makeText(this@FirewallSettingsActivity, R.string.hail_fw_root_not_found_message,
                            Toast.LENGTH_SHORT).show()
                    } else commitFirewallMode(oldMode, newMode)
                }
                return@setOnCheckedChangeListener
            }
            if (locked || (enabled && !FirewallUtils.checkBackendReady(this))) {
                checkModeRadio(oldMode)
                return@setOnCheckedChangeListener
            }
            commitFirewallMode(oldMode, newMode)
        }

        switchSkipConfirm.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_SKIP_ENABLE_CONFIRM, isChecked).apply()
        }

        switchSkipErrorDialog.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_SKIP_ERROR_DIALOG, isChecked).apply()

            TransitionManager.beginDelayedTransition(rootView, AutoTransition())
            cardKeepErrorApps.visibility = if (isChecked) View.VISIBLE else View.GONE

            if (!isChecked) {
                switchKeepErrorAppsSelected.isChecked = false
                sharedPreferences.edit().putBoolean(MainActivity.KEY_KEEP_ERROR_APPS_SELECTED, false).apply()
            }
        }

        switchRememberDeletedApps.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_REMEMBER_DISABLED_APPS, isChecked).apply()
        }

        switchAutoFirewallNewApps.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, isChecked).apply()
            setResult(RESULT_OK)
            AppMonitorService.sync(this)
        }

        switchKeepErrorAppsSelected.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_KEEP_ERROR_APPS_SELECTED, isChecked).apply()
        }

        bindVisibilitySwitch(
            switchShowSystemApps, MainActivity.KEY_SHOW_SYSTEM_APPS,
            R.string.hail_fw_show_system_apps, R.string.hail_fw_show_system_apps_uncheck_confirm, ::selectedSystemAppKeys
        )
        bindVisibilitySwitch(
            switchShowOtherProfiles, MainActivity.KEY_SHOW_OTHER_PROFILES,
            R.string.hail_fw_show_other_profiles, R.string.hail_fw_show_other_profiles_uncheck_confirm
        ) { selectedKeys().filterTo(mutableSetOf()) { AppKey.isSecondary(it) } }

        cardShowSystemApps.setOnClickListener {
            if (switchShowSystemApps.isEnabled) switchShowSystemApps.toggle()
        }
        cardShowOtherProfiles.setOnClickListener {
            if (switchShowOtherProfiles.isEnabled) switchShowOtherProfiles.toggle()
        }

        findViewById<View>(R.id.hail_fw_layoutScreenLockDelay).setOnClickListener { showScreenLockDelayDialog() }
        findViewById<View>(R.id.hail_fw_layoutAdbBroadcastUsage).setOnClickListener { showAdbBroadcastDialog() }

        listOf(switchSkipConfirm, switchSkipErrorDialog, switchKeepErrorAppsSelected, switchRememberDeletedApps, switchAutoFirewallNewApps)
            .forEach(::makeCardClickableForSwitch)
    }

    private fun screenLockDelay(): Int = sharedPreferences
        .getInt(MainActivity.KEY_SCREEN_LOCK_DELAY_SECONDS, MainActivity.DEFAULT_SCREEN_LOCK_DELAY_SECONDS)
        .coerceIn(2, 10)

    private fun updateScreenLockDelaySummary() {
        tvScreenLockDelayValue.text = getString(R.string.hail_fw_screen_lock_delay_value, screenLockDelay())
    }

    private fun showScreenLockDelayDialog() {
        val picker = NumberPicker(this).apply {
            minValue = 2
            maxValue = 10
            value = screenLockDelay()
            wrapSelectorWheel = false
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hail_fw_screen_lock_delay_dialog_title)
            .setView(picker)
            .setPositiveButton(R.string.hail_fw_apply) { _, _ ->
                sharedPreferences.edit().putInt(MainActivity.KEY_SCREEN_LOCK_DELAY_SECONDS, picker.value).apply()
                updateScreenLockDelaySummary()
                setResult(RESULT_OK)
            }
            .setNegativeButton(R.string.hail_fw_cancel, null)
            .show()
    }

    private fun showWhitelistInfoDialog() {
        val showPrompt = sharedPreferences.getBoolean("show_whitelist_prompt", true)
        if (!showPrompt) return

        val promptView = layoutInflater.inflate(R.layout.hail_fw_dialog_shizuku_prompt, null)
        val messageText: TextView = promptView.findViewById(R.id.hail_fw_shizuku_prompt_message_text)
        val checkbox: android.widget.CheckBox = promptView.findViewById(R.id.hail_fw_shizuku_prompt_do_not_show)

        messageText.text = getString(R.string.hail_fw_whitelist_info_system_apps_warning)
        checkbox.text = getString(R.string.hail_fw_dont_show_again)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hail_fw_firewall_mode_whitelist)
            .setView(promptView)
            .setPositiveButton(R.string.hail_fw_ok) { _, _ ->
                if (checkbox.isChecked) {
                    sharedPreferences.edit().putBoolean("show_whitelist_prompt", false).apply()
                }
            }
            .show()
    }

    private fun showAdbBroadcastDialog() {
        // The legacy guide targeted unauthenticated receivers. Keep the existing
        // entry point, but reveal credentials only after explicit user opt-in.
        startActivity(Intent(this, FirewallAutomationActivity::class.java))
    }
}
