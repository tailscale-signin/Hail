package com.aistra.hail.firewall.ui

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.transition.Transition
import android.transition.TransitionListenerAdapter
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.view.menu.MenuBuilder
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.automation.FirewallAutomationAccess
import com.aistra.hail.firewall.backup.FirewallBackupPolicy
import com.aistra.hail.firewall.profiles.ProfileTileSlots
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.services.ScreenLockMonitorService
import com.aistra.hail.firewall.services.ScreenLockModeWatchdogWorker
import com.aistra.hail.firewall.trackers.TrackerRegistry
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import kotlinx.coroutines.sync.withLock
import com.aistra.hail.firewall.ladb.LadbManager
import com.aistra.hail.firewall.security.AppLock
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.services.FloatingButtonService
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.shizuku.ShizukuSetupActivity
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import com.aistra.hail.firewall.utils.UpdateChecker
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.platform.MaterialContainerTransform
import com.google.android.material.transition.platform.MaterialContainerTransformSharedElementCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SettingsActivity : BaseActivity() {

    companion object {
        const val TRANSITION_NAME = "settings"
        private const val EXPORT_SCHEMA = "hail.firewall.preferences"
        private const val LEGACY_EXPORT_SCHEMA = "shizuwall.preferences"
        private const val LEGACY_EXPORT_VERSION = 3
        private const val MAX_BACKUP_BYTES = 4 * 1024 * 1024
        private const val AUTOMATION_MENU_ID = 0x48464101
        private const val LICENSES_MENU_ID = 0x48464102
        private val APP_LOCK_KEYS = setOf(AppLock.KEY_ENABLED, AppLock.KEY_PIN, AppLock.KEY_BIOMETRIC, AppLock.KEY_PIN_LENGTH)
        private const val EXPORT_VERSION = 4
    }

    private lateinit var sharedPreferences: SharedPreferences

    private fun containerTransform(ms: Long) = MaterialContainerTransform().apply {
        addTarget(android.R.id.content)
        duration = ms
        isElevationShadowEnabled = false
        addListener(object : TransitionListenerAdapter() {
            override fun onTransitionStart(transition: Transition) = layer(View.LAYER_TYPE_HARDWARE)
            override fun onTransitionEnd(transition: Transition) = layer(View.LAYER_TYPE_NONE)
            override fun onTransitionCancel(transition: Transition) = layer(View.LAYER_TYPE_NONE)
        })
    }

    private fun layer(type: Int) {
        findViewById<View>(R.id.hail_fw_settingsRoot)?.setLayerType(type, null)
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        uri?.let { lifecycleScope.launch { exportToUri(it) } }
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uris: Uri? ->
        uris?.let { lifecycleScope.launch { importFromUri(it) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setEnterSharedElementCallback(MaterialContainerTransformSharedElementCallback())
        window.enterTransition = null
        window.returnTransition = null
        window.sharedElementEnterTransition = containerTransform(450L)
        window.sharedElementReturnTransition = containerTransform(350L)
        super.onCreate(savedInstanceState)

        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE)

        enableEdgeToEdge()
        setContentView(R.layout.hail_fw_activity_settings)
        findViewById<View>(android.R.id.content).transitionName = TRANSITION_NAME

        val toolbar = findViewById<MaterialToolbar>(R.id.hail_fw_toolbar)
        setupSettingsChrome(R.id.hail_fw_settingsRoot, toolbar)
        setupToolbarMenu(toolbar)
        toolbar.setNavigationOnClickListener {
            if (isTaskRoot) {
                startActivity(Intent(this, MainActivity::class.java))
            }
            finishAfterTransition()
        }

        findViewById<LinearLayout>(R.id.hail_fw_rowAppearance).setOnClickListener {
            startActivity(Intent(this, AppearanceSettingsActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.hail_fw_rowFirewall).setOnClickListener {
            startActivity(Intent(this, FirewallSettingsActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.hail_fw_rowBackend).setOnClickListener {
            startActivity(Intent(this, BackendSettingsActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.hail_fw_rowNotifications).setOnClickListener {
            startActivity(Intent(this, NotificationsSettingsActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.hail_fw_rowSecurity).setOnClickListener {
            startActivity(Intent(this, SecuritySettingsActivity::class.java))
        }

        findViewById<LinearLayout>(R.id.hail_fw_btnDonate).setOnClickListener {
            val url = getString(R.string.hail_fw_buymeacoffee_url)
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }

        findViewById<LinearLayout>(R.id.hail_fw_btnGithub).setOnClickListener {
            val url = getString(R.string.hail_fw_github_url)
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }

        findViewById<LinearLayout>(R.id.hail_fw_btnWhatsNew).setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.hail_fw_changelog_title, UpdateChecker.installedVersionLabel(this)))
                .setMessage(getString(R.string.hail_fw_changelog_message))
                .setPositiveButton(R.string.hail_fw_ok, null)
                .show()
        }

        val switchAutoUpdate = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.hail_fw_switchAutoUpdate)
        switchAutoUpdate.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_AUTO_CHECK_UPDATES, false)
        switchAutoUpdate.setOnCheckedChangeListener { _, checked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_CHECK_UPDATES, checked).apply()
        }
        findViewById<View>(R.id.hail_fw_rowAutoUpdate).setOnClickListener { switchAutoUpdate.toggle() }
        findViewById<View>(R.id.hail_fw_btnCheckUpdate).setOnClickListener { button ->
            button.isEnabled = false
            lifecycleScope.launch {
                val release = withContext(Dispatchers.IO) { runCatching { UpdateChecker.fetchLatest() }.getOrNull() }
                val installedVersion = UpdateChecker.installedVersion(this@SettingsActivity)
                when {
                    release == null || installedVersion == null -> Toast.makeText(this@SettingsActivity, R.string.hail_fw_update_check_failed, Toast.LENGTH_SHORT).show()
                    UpdateChecker.isNewer(release.tag, installedVersion) -> UpdateChecker.showDialog(this@SettingsActivity, release)
                    else -> Toast.makeText(this@SettingsActivity, R.string.hail_fw_update_up_to_date, Toast.LENGTH_SHORT).show()
                }
                button.isEnabled = true
            }
        }

        findViewById<LinearLayout>(R.id.hail_fw_btnContactDeveloper).setOnClickListener {
            val address = getString(R.string.hail_fw_contact_developer_email)
            val subject = getString(R.string.hail_fw_contact_developer_subject)
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$address?subject=" + Uri.encode(subject))
                putExtra(Intent.EXTRA_EMAIL, arrayOf(address))
                putExtra(Intent.EXTRA_SUBJECT, subject)
            }
            try {
                startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Snackbar.make(
                    findViewById(R.id.hail_fw_settingsRoot),
                    getString(R.string.hail_fw_contact_developer_no_app),
                    Snackbar.LENGTH_SHORT
                ).show()
            }
        }

        val tvVersion = findViewById<TextView>(R.id.hail_fw_tvVersion)
        tvVersion.text = getString(R.string.hail_fw_version_format, UpdateChecker.installedVersionLabel(this))
    }

    @SuppressLint("RestrictedApi")
    private fun setupToolbarMenu(toolbar: MaterialToolbar) {
        toolbar.inflateMenu(R.menu.hail_fw_menu_settings)
        toolbar.menu.add(0, AUTOMATION_MENU_ID, 0, "Firewall automation")
        toolbar.menu.add(0, LICENSES_MENU_ID, 1, "Firewall licenses")
        toolbar.menu.findItem(R.id.hail_fw_action_reset_app)?.title = "Reset Firewall"
        (toolbar.menu as? MenuBuilder)?.setOptionalIconsVisible(true)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                AUTOMATION_MENU_ID -> {
                    startActivity(Intent(this, FirewallAutomationActivity::class.java))
                    true
                }
                LICENSES_MENU_ID -> {
                    FirewallLegalNotices.show(this)
                    true
                }
                R.id.hail_fw_action_shizuku_guide -> {
                    startActivity(Intent(this, ShizukuSetupActivity::class.java))
                    true
                }
                R.id.hail_fw_action_export_settings -> {
                    createDocumentLauncher.launch("hail_firewall_settings.json")
                    true
                }
                R.id.hail_fw_action_import_settings -> {
                    openDocumentLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                    true
                }
                R.id.hail_fw_action_reset_app -> {
                    showResetConfirmationDialog()
                    true
                }
                else -> false
            }
        }
    }

    private fun showResetConfirmationDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Reset Firewall?")
            .setMessage("Disable Firewall and remove its selections, profiles, appearance settings and automation access. Hail’s app list, freeze settings, shortcuts and other data stay intact. If active rules cannot be cleared, reset stops and preserves the saved Firewall state.")
            .setPositiveButton("Reset Firewall") { _, _ -> resetApp() }
            .setNegativeButton(getString(R.string.hail_fw_cancel), null)
            .show()
    }

    private fun resetApp() {
        lifecycleScope.launch {
            try {
                FirewallAutomationAccess.setEnabled(this@SettingsActivity, false)
                if (!performBestEffortFirewallCleanup()) {
                    throw IllegalStateException("Start the selected backend and turn Firewall off before resetting it")
                }
                stopResetSensitiveComponents()
                val reset = withContext(Dispatchers.IO) {
                    FirewallUtils.stateLock.withLock {
                        check(!FirewallUtils.loadFirewallEnabled(sharedPreferences) && FirewallUtils.loadActivePackages(sharedPreferences).isEmpty()) {
                            "Firewall state changed during reset; try again"
                        }
                        for (profile in ProfilesStore.getProfiles(this@SettingsActivity)) {
                            ProfileTileSlots.releaseSlot(this@SettingsActivity, profile)
                        }
                        val stores = firewallPreferenceFiles() + setOf(TrackerRegistry.PREFS_NAME, "hail_firewall_adb_logs", "hail_firewall_adb_ui")
                        val cleared = stores.map { store ->
                            com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
                                getSharedPreferences(store, MODE_PRIVATE).edit().clear().commit()
                            }
                        }.all { it }
                        check(cleared) { "Firewall settings could not be cleared" }
                        check(createDeviceProtectedStorageContext().getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE).edit().clear().commit()) {
                            "Firewall boot settings could not be cleared"
                        }
                        FirewallAutomationAccess.reset(this@SettingsActivity)
                        cleared
                    }
                }
                check(reset)
                LadbManager.getInstance(this@SettingsActivity).clearAllConfig()
                ScreenLockMonitorService.sync(this@SettingsActivity)
                refreshFirewallWidgets()
                Toast.makeText(this@SettingsActivity, "Firewall reset", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "Firewall was not reset: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun stopResetSensitiveComponents() {
        try { stopService(Intent(this, AppMonitorService::class.java)) } catch (_: Exception) {}
        // Firewall cleanup already requested Off; host privacy automation may
        // still own the shared task observer and its foreground notification.
        ForegroundDetectionService.sync(this)
        try { stopService(Intent(this, ScreenLockMonitorService::class.java)) } catch (_: Exception) {}
        try { ScreenLockModeWatchdogWorker.sync(this, false) } catch (_: Exception) {}
        try { FloatingButtonService.stop(this) } catch (_: Exception) {}
        // Never cancel Hail's unrelated notifications.
        val ownedChannels = setOf(AppMonitorService.CHANNEL_ID_SILENT, AppMonitorService.CHANNEL_ID_LOUD,
            FloatingButtonService.CHANNEL_ID, "screen_lock_mode_channel")
        (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.let { manager ->
            manager.activeNotifications.filter { it.notification.channelId in ownedChannels }
                .forEach { manager.cancel(it.tag, it.id) }
        }
    }

    private suspend fun performBestEffortFirewallCleanup(): Boolean {
        // A queued On may not have written verified state yet. Submit the explicit stop
        // through the same coordinator before reset/import can clear its pending command.
        if (!FirewallOperations.state.value.busy && !FirewallOperations.hasPendingControls(this) &&
            !FirewallUtils.loadFirewallEnabled(sharedPreferences) && FirewallUtils.loadActivePackages(sharedPreferences).isEmpty() &&
            !PerUidFirewall.hasRecoveryState(this)) return true
        return FirewallOperations.toggle(applicationContext, false).await().success
    }

    private fun firewallPreferenceFiles(): Set<String> =
        setOf(MainActivity.PREF_NAME, "hail_firewall_ui", LadbManager.PREFS_NAME, "hail_firewall_daemon")

    private fun refreshFirewallWidgets() {
        sendBroadcast(Intent(this, FirewallWidgetProvider::class.java).setAction(MainActivity.ACTION_FIREWALL_STATE_CHANGED))
        ProfileWidgetProvider.refreshAll(this)
    }

    private fun excludedBackupKeys(): Set<String> = APP_LOCK_KEYS + setOf(
        MainActivity.KEY_FIREWALL_ENABLED, MainActivity.KEY_ACTIVE_PACKAGES,
        MainActivity.KEY_FIREWALL_SAVED_ELAPSED, MainActivity.KEY_FIREWALL_UPDATE_TS,
        MainActivity.KEY_SMART_FOREGROUND_APP, MainActivity.KEY_SHIZUKU_SERVER_ID,
        ForegroundDetectionService.KEY_TEMPORARY_PACKAGES,
        LadbManager.KEY_IS_PAIRED, LadbManager.KEY_LAST_ERROR_LOG, "daemon_token"
    )

    private suspend fun exportToUri(uri: Uri) {
        withContext(Dispatchers.IO) {
            try {
                val files = JSONObject().apply {
                    put(
                        MainActivity.PREF_NAME,
                        exportSharedPreferences(
                            MainActivity.PREF_NAME,
                            setOf(
                                MainActivity.KEY_FIREWALL_ENABLED,
                                MainActivity.KEY_ACTIVE_PACKAGES,
                                MainActivity.KEY_FIREWALL_SAVED_ELAPSED,
                                MainActivity.KEY_FIREWALL_UPDATE_TS,
                                MainActivity.KEY_SMART_FOREGROUND_APP,
                                MainActivity.KEY_SHIZUKU_SERVER_ID,
                                AppLock.KEY_ENABLED,
                                AppLock.KEY_PIN,
                                AppLock.KEY_BIOMETRIC,
                                AppLock.KEY_PIN_LENGTH
                            )
                        )
                    )
                    put("hail_firewall_ui", exportSharedPreferences("hail_firewall_ui"))
                    put(LadbManager.PREFS_NAME, exportSharedPreferences(LadbManager.PREFS_NAME))
                    put("hail_firewall_daemon", exportSharedPreferences("hail_firewall_daemon"))
                }

                val exportJson = JSONObject().apply {
                    put("schema", EXPORT_SCHEMA)
                    put("version", EXPORT_VERSION)
                    put("exported_at", System.currentTimeMillis())
                    put("files", files)
                }

                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(exportJson.toString(2).toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: throw IllegalStateException("Unable to open output stream")

                withContext(Dispatchers.Main) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.hail_fw_export_successful), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.hail_fw_export_failed, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private suspend fun importFromUri(uri: Uri) {
        withContext(Dispatchers.IO) {
            try {
                val content = contentResolver.openInputStream(uri)?.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= MAX_BACKUP_BYTES) { "Firewall backup is too large" }
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                } ?: throw IllegalStateException("Unable to open input stream")

                val obj = JSONObject(content)
                val schema = obj.optString("schema")
                val maximumVersion = if (schema == LEGACY_EXPORT_SCHEMA) LEGACY_EXPORT_VERSION else EXPORT_VERSION
                if (schema !in setOf(EXPORT_SCHEMA, LEGACY_EXPORT_SCHEMA) || obj.optInt("version", 1) !in 1..maximumVersion) {
                    throw IllegalArgumentException("Unsupported backup format")
                }
                normalizeLegacyBackupStores(obj)
                validateBackupStores(obj)
                check(performBestEffortFirewallCleanup()) { "Turn Firewall off with the selected backend before importing settings" }
                stopResetSensitiveComponents()
                FirewallUtils.stateLock.withLock {
                    check(!FirewallUtils.loadFirewallEnabled(sharedPreferences) && FirewallUtils.loadActivePackages(sharedPreferences).isEmpty()) {
                        "Firewall state changed during import; try again"
                    }
                    check(importStructuredBackup(obj)) { "No Firewall settings were imported" }
                    FirewallUtils.saveFirewallEnabled(this@SettingsActivity, sharedPreferences, false)
                    FirewallUtils.saveActivePackages(sharedPreferences, emptySet())
                }

                val sp = getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE)
                sanitizeSelectedApps(sp)

                val isMonitorEnabled = sp.getBoolean(MainActivity.KEY_APP_MONITOR_ENABLED, false) ||
                    sp.getBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false) ||
                    sp.getBoolean(MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false)
                val monitorIntent = Intent(this@SettingsActivity, AppMonitorService::class.java)
                try {
                    if (isMonitorEnabled) {
                        startForegroundService(monitorIntent)
                    } else {
                        stopService(monitorIntent)
                    }
                } catch (_: Exception) {
                }

                getSharedPreferences("hail_firewall_ui", MODE_PRIVATE).edit()
                    .putBoolean("onboarding_complete", true)
                    .apply()

                withContext(Dispatchers.Main) {
                    setResult(RESULT_OK)
                    Toast.makeText(this@SettingsActivity, getString(R.string.hail_fw_import_successful), Toast.LENGTH_SHORT).show()
                    recreateWithAnimation()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.hail_fw_import_failed, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exportSharedPreferences(
        sharedPreferencesName: String,
        excludedKeys: Set<String> = emptySet()
    ): JSONObject {
        val sharedPreferencesMap = getSharedPreferences(sharedPreferencesName, MODE_PRIVATE).all
        val entries = JSONArray()

        for (key in sharedPreferencesMap.keys.sorted()) {
            if (key in excludedKeys || key in excludedBackupKeys()) continue
            if (FirewallBackupPolicy.expectedType(sharedPreferencesName, key) == null) continue
            val value = sharedPreferencesMap[key] ?: continue
            val entry = JSONObject().put("key", key)

            when (value) {
                is Boolean -> {
                    entry.put("type", "boolean")
                    entry.put("value", value)
                }
                is String -> {
                    entry.put("type", "string")
                    entry.put("value", value)
                }
                is Int -> {
                    entry.put("type", "int")
                    entry.put("value", value)
                }
                is Long -> {
                    entry.put("type", "long")
                    entry.put("value", value)
                }
                is Float -> {
                    entry.put("type", "float")
                    entry.put("value", value.toDouble())
                }
                is Set<*> -> {
                    val stringSet = value.filterIsInstance<String>().toSet()
                    val arr = JSONArray()
                    stringSet.sorted().forEach { arr.put(it) }
                    entry.put("type", "string_set")
                    entry.put("value", arr)
                }
                else -> continue
            }

            if (FirewallBackupPolicy.shouldImport(sharedPreferencesName, key, entry.getString("type"), entry.get("value"))) {
                entries.put(entry)
            }
        }

        return JSONObject().put("entries", entries)
    }

    private fun validateBackupStores(root: JSONObject) {
        val files = root.optJSONObject("files") ?: throw IllegalArgumentException("Missing Firewall settings")
        val allowed = firewallPreferenceFiles()
        require(files.length() in 1..allowed.size) { "Invalid Firewall settings files" }
        for (name in files.keys()) {
            require(name in allowed) { "Backup contains settings outside Firewall" }
            val entries = files.optJSONObject(name)?.optJSONArray("entries")
                ?: throw IllegalArgumentException("Invalid Firewall settings entries")
            require(entries.length() <= 20000) { "Too many settings entries" }
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: throw IllegalArgumentException("Invalid settings entry")
                val key = entry.optString("key")
                require(key.isNotBlank() && key.length <= 256 && key.none(Char::isISOControl)) { "Invalid settings key" }
                FirewallBackupPolicy.shouldImport(name, key, entry.optString("type"), entry.opt("value"))
            }
        }
    }

    /** Only these upstream file names may enter the new firewall namespace. */
    private fun normalizeLegacyBackupStores(root: JSONObject) {
        if (root.optString("schema") != LEGACY_EXPORT_SCHEMA) return
        val legacyFiles = root.optJSONObject("files") ?: throw IllegalArgumentException("Missing Firewall settings")
        val names = mapOf(
            "ShizuWallPrefs" to MainActivity.PREF_NAME,
            "app_prefs" to "hail_firewall_ui",
            "ladb_prefs" to LadbManager.PREFS_NAME,
            "daemon_prefs" to "hail_firewall_daemon"
        )
        val files = JSONObject()
        for (name in legacyFiles.keys()) {
            val target = names[name] ?: throw IllegalArgumentException("Backup contains settings outside Firewall")
            files.put(target, legacyFiles.get(name))
        }
        root.put("files", files)
        root.put("schema", EXPORT_SCHEMA)
    }

    private fun importStructuredBackup(root: JSONObject): Boolean {
        validateBackupStores(root)
        val files = root.optJSONObject("files")
        if (files == null) {
            android.util.Log.w("SettingsActivity", "Import failed: missing files object")
            return false
        }
        val fileNames = files.keys()

        var success = false
        while (fileNames.hasNext()) {
            val sharedPreferencesName = fileNames.next()
            val fileObj = files.optJSONObject(sharedPreferencesName)
            if (fileObj == null) {
                android.util.Log.w("SettingsActivity", "Import warning: missing object for $sharedPreferencesName")
                continue
            }
            val entries = fileObj.optJSONArray("entries")
            if (entries == null) {
                android.util.Log.w("SettingsActivity", "Import warning: missing entries for $sharedPreferencesName")
                continue
            }

            com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
                if (sharedPreferencesName == MainActivity.PREF_NAME)
                    com.aistra.hail.firewall.utils.TimedFirewallPauses.cancelAllForProfile(getSharedPreferences(sharedPreferencesName, MODE_PRIVATE))
                val editor = getSharedPreferences(sharedPreferencesName, MODE_PRIVATE).edit()
                for (i in 0 until entries.length()) {
                    val entry = entries.optJSONObject(i) ?: continue
                    if (entry.optString("key") in excludedBackupKeys()) continue
                    if (!FirewallBackupPolicy.shouldImport(sharedPreferencesName, entry.optString("key"), entry.optString("type"), entry.opt("value"))) continue
                    applyPreferenceEntry(editor, entry)
                }
                check(editor.commit()) { "Firewall settings could not be saved" }
            }
            success = true
        }
        return success
    }

    private fun applyPreferenceEntry(editor: SharedPreferences.Editor, entry: JSONObject) {
        val key = entry.optString("key", "")
        if (key.isEmpty()) return

        when (entry.optString("type", "")) {
            "boolean" -> editor.putBoolean(key, entry.optBoolean("value"))
            "string" -> editor.putString(key, if (entry.isNull("value")) null else entry.optString("value"))
            "int" -> {
                val longValue = entry.getLong("value")
                if (longValue in Int.MIN_VALUE..Int.MAX_VALUE) {
                    editor.putInt(key, longValue.toInt())
                }
            }
            "long" -> editor.putLong(key, entry.optLong("value"))
            "float" -> editor.putFloat(key, entry.optDouble("value").toFloat())
            "string_set" -> editor.putStringSet(key, jsonArrayToStringSet(entry.optJSONArray("value")))
        }
    }

    private fun jsonArrayToStringSet(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        val result = linkedSetOf<String>()
        for (i in 0 until array.length()) {
            val value = array.optString(i, null)
            if (!value.isNullOrEmpty()) result.add(value)
        }
        return result
    }

    private fun sanitizeSelectedApps(sp: SharedPreferences) {
        val selected = sp.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()) ?: emptySet()
        val filtered = selected
            .filterNot { ShizukuPackageResolver.isShizukuPackage(this, it) }
            .filterTo(mutableSetOf()) { PerUidFirewall.isBlockableKey(this, it) }
        val excluded = selected - filtered
        com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
            val latest = sp.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() - excluded
            sp.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, latest)
                .putInt(MainActivity.KEY_SELECTED_COUNT, latest.size).apply()
        }
    }
}
