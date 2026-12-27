package com.aistra.hail.firewall.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.services.FloatingButtonService
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton

class NotificationsSettingsActivity : BaseActivity() {

    private lateinit var sharedPreferences: SharedPreferences

    private lateinit var switchAppMonitor: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchFirewallStatusNotification: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchFloatingButton: androidx.appcompat.widget.SwitchCompat

    // Keep the requested setting distinct from the system activity. Recreating a view or
    // returning from a denied permission must never enable something merely because it exists.
    private var pendingKey: String? = null
    private var waiting = false
    private var updating = false
    private val notificationGrant = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        finishPermission(granted && notificationsAllowed())
    }
    private val notificationSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishPermission(notificationsAllowed())
    }
    private val overlaySettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishPermission(Settings.canDrawOverlays(this))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

        enableEdgeToEdge()
        setContentView(R.layout.hail_fw_activity_settings_notifications)

        val toolbar = findViewById<MaterialToolbar>(R.id.hail_fw_toolbar)
        setupSettingsChrome(R.id.hail_fw_notificationsSettingsRoot, toolbar)

        switchAppMonitor = findViewById(R.id.hail_fw_switchAppMonitor)
        switchFirewallStatusNotification = findViewById(R.id.hail_fw_switchFirewallStatusNotification)
        switchFloatingButton = findViewById(R.id.hail_fw_switchFloatingButton)
        findViewById<MaterialButton>(R.id.hail_fw_btnFloatingButtonSettings).setOnClickListener {
            startActivity(Intent(this, FloatingButtonSettingsActivity::class.java))
        }

        pendingKey = savedInstanceState?.getString("pending_notification_setting")
        waiting = pendingKey != null && savedInstanceState?.getBoolean("waiting_for_system") == true
        switchAppMonitor.isSaveEnabled = false
        switchFirewallStatusNotification.isSaveEnabled = false
        switchFloatingButton.isSaveEnabled = false
        loadSettings()
        setupListeners()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pending_notification_setting", pendingKey)
        outState.putBoolean("waiting_for_system", waiting)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        loadSettings()
        if (!waiting) continueRequest()
    }

    private fun notificationsAllowed(): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(this).areNotificationsEnabled()

    private fun loadSettings() {
        updating = true
        try {
            switchAppMonitor.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_APP_MONITOR_ENABLED, false)
            switchFirewallStatusNotification.isChecked =
                sharedPreferences.getBoolean(MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false)
            switchFloatingButton.isChecked =
                sharedPreferences.getBoolean(FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED, false)
        } finally { updating = false }
    }

    private fun finishPermission(granted: Boolean) {
        if (!waiting || pendingKey == null) return
        waiting = false
        if (!granted) {
            pendingKey = null
            Toast.makeText(this, R.string.hail_fw_permission_denied, Toast.LENGTH_SHORT).show()
            loadSettings()
        } else if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) continueRequest()
    }

    private fun continueRequest() {
        val key = pendingKey ?: return
        if (waiting || isFinishing || isDestroyed) return
        if (sharedPreferences.getBoolean(key, false)) {
            pendingKey = null
            loadSettings()
            return
        }
        val next = FirewallRequestPolicy.next(key == FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED,
            Settings.canDrawOverlays(this), notificationsAllowed())
        waiting = true
        try {
            when (next) {
                FirewallRequestPolicy.Permission.OVERLAY -> overlaySettings.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                FirewallRequestPolicy.Permission.NOTIFICATIONS -> {
                    val permission = android.Manifest.permission.POST_NOTIFICATIONS
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(this, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                        (!sharedPreferences.getBoolean("has_asked_notif", false) ||
                            shouldShowRequestPermissionRationale(permission))) {
                        notificationGrant.launch(permission)
                        sharedPreferences.edit().putBoolean("has_asked_notif", true).apply()
                    } else {
                        val page = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                        notificationSettings.launch(page)
                    }
                }
                FirewallRequestPolicy.Permission.APPLY -> {
                    pendingKey = null
                    waiting = false
                    commit(key, true)
                }
            }
        } catch (_: RuntimeException) {
            pendingKey = null
            waiting = false
            loadSettings()
            Toast.makeText(this, R.string.hail_fw_cannot_start, Toast.LENGTH_LONG).show()
        }
    }

    private fun commit(key: String, enabled: Boolean) {
        val prior = sharedPreferences.getBoolean(key, false)
        if (prior == enabled) { loadSettings(); return }
        sharedPreferences.edit().putBoolean(key, enabled).apply()
        try {
            if (key == FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED) {
                if (enabled) FloatingButtonService.start(this) else FloatingButtonService.stop(this)
            } else AppMonitorService.sync(this)
            setResult(RESULT_OK)
        } catch (_: RuntimeException) {
            // Keep an explicit stop request even when Android refuses to start a replacement service.
            if (enabled) sharedPreferences.edit().putBoolean(key, prior).apply()
            Toast.makeText(this, R.string.hail_fw_cannot_start, Toast.LENGTH_LONG).show()
        }
        loadSettings()
    }

    private fun setupListeners() {
        for ((button, key) in listOf(
            switchAppMonitor to MainActivity.KEY_APP_MONITOR_ENABLED,
            switchFirewallStatusNotification to MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION,
            switchFloatingButton to FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED
        )) {
            button.setOnCheckedChangeListener { _, checked ->
                if (updating) return@setOnCheckedChangeListener
                loadSettings()
                if (!checked) commit(key, false)
                else if (pendingKey == null) {
                    pendingKey = key
                    continueRequest()
                }
            }
            makeCardClickableForSwitch(button)
        }
    }
}
