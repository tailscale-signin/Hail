package com.aistra.hail.app

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.aistra.hail.BuildConfig
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.utils.HFiles
import com.aistra.hail.widget.HomeSurfaceRefresh
import com.aistra.hail.work.HWork
import org.json.JSONArray
import org.json.JSONObject

object HailData {
    const val URL_WHY_FREE_SOFTWARE = "https://www.gnu.org/philosophy/free-software-even-more-important.html"
    const val URL_GITHUB = "https://github.com/tailscale-signin/Hail"
    const val URL_README = "$URL_GITHUB#readme"
    const val URL_RELEASES = "$URL_GITHUB/releases"
    const val URL_TELEGRAM = "https://t.me/+yvRXYTounDIxODFl"
    const val URL_QQ = "http://qm.qq.com/cgi-bin/qm/qr?k=I2g_Ymanc6bQMo4cVKTG0knARE0twtSG"
    const val URL_FDROID = "https://f-droid.org/packages/com.aistra.hail"
    const val URL_ALIPAY = "https://qr.alipay.com/tsx02922ajwj6xekqyd1rbf"
    const val URL_ALIPAY_API = "alipays://platformapi/startapp?saId=10000007&qrcode=$URL_ALIPAY"
    const val URL_KOFI = "https://ko-fi.com/aistra0528"
    const val URL_LIBERAPAY = "https://liberapay.com/aistra0528"
    const val URL_PAYPAL = "https://www.paypal.me/aistra0528"
    const val URL_TRANSLATE = "https://hosted.weblate.org/engage/hail/"
    const val VERSION = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    private const val KEY_ID = "id"
    const val KEY_TAG = "tag"
    private const val KEY_TAGS = "tags"
    private const val KEY_PINNED = "pinned"
    private const val KEY_WHITELISTED = "whitelisted"
    const val KEY_PACKAGE = "package"
    const val KEY_FROZEN = "frozen"
    const val SORT_BY = "sort_by"
    const val SORT_NAME = "name"
    const val SORT_INSTALL = "install"
    const val SORT_UPDATE = "update"
    const val SORT_TRACKERS = "trackers"
    const val SORT_RISK_RECOMMENDED = "risk_recommended"
    const val SORT_RISK_UNSAFE = "risk_unsafe"
    val APP_SORT_VALUES = listOf(SORT_NAME, SORT_RISK_RECOMMENDED, SORT_RISK_UNSAFE, SORT_INSTALL, SORT_UPDATE, SORT_TRACKERS)
    const val FILTER_USER_APPS = "filter_user_apps"
    const val FILTER_SYSTEM_APPS = "filter_system_apps"
    const val FILTER_FROZEN_APPS = "filter_frozen_apps"
    const val FILTER_UNFROZEN_APPS = "filter_unfrozen_apps"
    const val FILTER_RISK_LEVEL = "filter_risk_level"
    const val OWNER = "owner_"
    const val DHIZUKU = "dhizuku_"
    const val SU = "su_"
    const val JAILBREAK = "jailbreak_"
    const val SHIZUKU = "shizuku_"
    const val ISLAND = "island_"
    const val PRIVAPP = "privapp_"
    const val STOP = "stop"
    const val DISABLE = "disable"
    const val HIDE = "hide"
    const val SUSPEND = "suspend"
    const val WORKING_MODE = "working_mode"
    const val REBOOT_SAFE_FREEZING = "reboot_safe_freezing"
    const val MODE_DEFAULT = "default"
    const val MODE_SHIZUKU_STOP = SHIZUKU + STOP
    const val MODE_SHIZUKU_DISABLE = SHIZUKU + DISABLE
    const val MODE_SHIZUKU_HIDE = SHIZUKU + HIDE
    const val MODE_SHIZUKU_SUSPEND = SHIZUKU + SUSPEND
    const val MODE_SU_STOP = SU + STOP
    const val MODE_SU_DISABLE = SU + DISABLE
    const val MODE_SU_HIDE = SU + HIDE
    const val MODE_SU_SUSPEND = SU + SUSPEND
    const val MODE_JAILBREAK_DISABLE = JAILBREAK + DISABLE
    const val MODE_DHIZUKU_HIDE = DHIZUKU + HIDE
    const val MODE_DHIZUKU_SUSPEND = DHIZUKU + SUSPEND
    const val MODE_OWNER_HIDE = OWNER + HIDE
    const val MODE_OWNER_SUSPEND = OWNER + SUSPEND
    const val MODE_ISLAND_HIDE = ISLAND + HIDE
    const val MODE_ISLAND_SUSPEND = ISLAND + SUSPEND
    const val MODE_PRIVAPP_STOP = PRIVAPP + STOP
    const val MODE_PRIVAPP_DISABLE = PRIVAPP + DISABLE
    val WORKING_MODE_VALUES = listOf(
        MODE_DEFAULT,
        MODE_SHIZUKU_STOP,
        MODE_SHIZUKU_DISABLE,
        MODE_SHIZUKU_HIDE,
        MODE_SHIZUKU_SUSPEND,
        MODE_SU_STOP,
        MODE_SU_DISABLE,
        MODE_SU_HIDE,
        MODE_SU_SUSPEND,
        MODE_JAILBREAK_DISABLE,
        MODE_DHIZUKU_HIDE,
        MODE_DHIZUKU_SUSPEND,
        MODE_OWNER_HIDE,
        MODE_OWNER_SUSPEND,
        MODE_ISLAND_HIDE,
        MODE_ISLAND_SUSPEND,
        MODE_PRIVAPP_STOP,
        MODE_PRIVAPP_DISABLE
    )
    const val RECENT_SHORTCUTS = "recent_app_shortcuts"
    const val BIOMETRIC_LOGIN = "biometric_login"
    const val APP_THEME = "app_theme"
    const val FOLLOW_SYSTEM = "follow_system"
    const val THEME_LIGHT = "theme_light"
    const val THEME_DARK = "theme_dark"
    val APP_THEME_VALUES = listOf(FOLLOW_SYSTEM, THEME_LIGHT, THEME_DARK)
    const val ICON_PACK = "icon_pack"
    const val GRAYSCALE_ICON = "grayscale_icon"
    const val COMPACT_ICON = "compact_icon"
    const val SYNTHESIZE_ADAPTIVE_ICONS = "synthesize_adaptive_icons"
    const val HOME_FONT_SIZE = "home_font_size_f"
    const val FUZZY_SEARCH = "fuzzy_search"
    const val NINE_KEY_SEARCH = "nine_key"
    const val TILE_ACTION = "tile_action"
    const val ACTION_NONE = "none"
    const val ACTION_FREEZE_ALL = "freeze_all"
    const val ACTION_UNFREEZE_ALL = "unfreeze_all"
    const val ACTION_FREEZE_NON_WHITELISTED = "freeze_non_whitelisted"
    const val ACTION_LOCK = "lock"
    const val ACTION_LOCK_FREEZE = "lock_freeze"
    val TILE_ACTION_VALUES =
        listOf(
            AUTO_FREEZE_AFTER_LOCK,
            ACTION_FREEZE_ALL,
            ACTION_UNFREEZE_ALL,
            ACTION_FREEZE_NON_WHITELISTED,
            ACTION_LOCK,
            ACTION_LOCK_FREEZE
        )
    const val AUTO_FREEZE_AFTER_LOCK = "auto_freeze_after_lock"
    const val AUTO_FREEZE_DELAY = "auto_freeze_delay_f"
    const val SKIP_WHILE_CHARGING = "skip_while_charging"
    const val SKIP_FOREGROUND_APP = "skip_foreground_app"
    const val SKIP_NOTIFYING_APP = "skip_notifying_app"
    const val DYNAMIC_SHORTCUT_ACTION = "dynamic_shortcut_action"
    val DYNAMIC_SHORTCUT_ACTIONS = listOf(
        ACTION_NONE,
        ACTION_FREEZE_ALL,
        ACTION_UNFREEZE_ALL,
        ACTION_FREEZE_NON_WHITELISTED,
        ACTION_LOCK,
        ACTION_LOCK_FREEZE
    )

    private val automationChanges = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (key) {
            AUTO_FREEZE_AFTER_LOCK -> if (!prefs.getBoolean(key, false)) HWork.cancelScreenOffAutoFreeze(disabled = true)
            SKIP_NOTIFYING_APP, WORKING_MODE -> app.setAutoFreezeService()
        }
    }
    private val sp = PreferenceManager.getDefaultSharedPreferences(app).also {
        it.registerOnSharedPreferenceChangeListener(automationChanges)
    }
    val sortBy get() = sp.getString(SORT_BY, SORT_NAME)
    val filterUserApps get() = sp.getBoolean(FILTER_USER_APPS, true)
    val filterSystemApps get() = sp.getBoolean(FILTER_SYSTEM_APPS, false)
    val filterFrozenApps get() = sp.getBoolean(FILTER_FROZEN_APPS, true)
    val filterUnfrozenApps get() = sp.getBoolean(FILTER_UNFROZEN_APPS, true)
    val appRiskFilter get() = AppRiskFilter.fromPreference(sp.getString(FILTER_RISK_LEVEL, null))
    val workingMode get() = sp.getString(WORKING_MODE, MODE_DEFAULT)!!
    val rebootSafeFreezing get() = sp.getBoolean(REBOOT_SAFE_FREEZING, false)
    val recentShortcuts get() = sp.getBoolean(RECENT_SHORTCUTS, false)
    val biometricLogin get() = sp.getBoolean(BIOMETRIC_LOGIN, false)
    // Keep startup and launcher-hosted resources dark even when restoring an older light preference.
    val appTheme get() = THEME_DARK
    val iconPack get() = sp.getString(ICON_PACK, ACTION_NONE)!!
    val grayscaleIcon get() = sp.getBoolean(GRAYSCALE_ICON, true)
    val compactIcon get() = sp.getBoolean(COMPACT_ICON, false)
    val synthesizeAdaptiveIcons get() = sp.getBoolean(SYNTHESIZE_ADAPTIVE_ICONS, false)
    val homeFontSize get() = sp.getFloat(HOME_FONT_SIZE, 14f)
    val fuzzySearch get() = sp.getBoolean(FUZZY_SEARCH, false)
    val nineKeySearch get() = sp.getBoolean(NINE_KEY_SEARCH, false)
    val tileAction get() = sp.getString(TILE_ACTION, AUTO_FREEZE_AFTER_LOCK)!!
    var autoFreezeAfterLock
        get() = sp.getBoolean(AUTO_FREEZE_AFTER_LOCK, false)
        set(value) = sp.edit { putBoolean(AUTO_FREEZE_AFTER_LOCK, value) }
    val autoFreezeDelay get() = sp.getFloat(AUTO_FREEZE_DELAY, 0f).toLong()
    val skipWhileCharging get() = sp.getBoolean(SKIP_WHILE_CHARGING, false)
    val skipForegroundApp get() = sp.getBoolean(SKIP_FOREGROUND_APP, false)
    val skipNotifyingApp get() = sp.getBoolean(SKIP_NOTIFYING_APP, false)
    val dynamicShortcutAction get() = sp.getString(DYNAMIC_SHORTCUT_ACTION, ACTION_NONE)!!

    private val dir = "${app.filesDir.path}/v1"
    private val appsPath = "$dir/apps.json"
    private val tagsPath = "$dir/tags.json"

    private const val STORED_APPS = "managed_apps_json"
    private const val STORED_TAGS = "managed_tags_json"

    @Volatile private lateinit var savedSelection: ManagedSelection
    internal val selection: ManagedSelection
        get() {
            checkedList // The lazy initializer publishes the initial snapshot.
            return savedSelection
        }

    val checkedList: MutableList<AppInfo> by lazy {
        mutableListOf<AppInfo>().apply {
            val source = sp.getString(STORED_APPS, null) ?: HFiles.read(appsPath)
            if (!source.isNullOrBlank()) {
                try {
                    val json = JSONArray(source)
                    for (i in 0 until json.length()) {
                        // A corrupt item must not silently drop later entries or their exemptions.
                        try {
                            val entry = json.getJSONObject(i)
                            val pkg = entry.get(KEY_PACKAGE) as? String ?: continue
                            if (pkg.isBlank()) continue
                            add(AppInfo(
                                packageName = pkg,
                                pinned = entry.optBoolean(KEY_PINNED),
                                whitelisted = entry.optBoolean(KEY_WHITELISTED),
                                tagIdList = entry.optJSONArray(KEY_TAGS)?.let {
                                    MutableList(it.length()) { index -> it.getInt(index) }
                                } ?: mutableListOf(entry.optInt(KEY_TAG))
                            ))
                        } catch (invalid: org.json.JSONException) {
                            com.aistra.hail.utils.HLog.e(invalid)
                        }
                    }
                } catch (invalid: org.json.JSONException) {
                    com.aistra.hail.utils.HLog.e(invalid)
                }
            }
        }.also { savedSelection = ManagedSelection(it) }
    }

    private fun publishSelection() {
        val previous = savedSelection
        val next = ManagedSelection(checkedList)
        savedSelection = next
        if (previous.packages != next.packages) HomeSurfaceRefresh.schedule(app)
    }

    fun isChecked(packageName: String): Boolean = checkedList.any { it.packageName == packageName }

    fun addCheckedApp(packageName: String, tagId: Int = 0, saveApps: Boolean = true) {
        if (isChecked(packageName)) return
        checkedList.add(AppInfo(packageName, tagIdList = mutableListOf(tagId)))
        if (saveApps) saveApps()
    }

    fun removeCheckedApp(packageName: String, saveApps: Boolean = true) {
        checkedList.removeAll { it.packageName == packageName }
        if (saveApps) saveApps()
    }

    fun saveApps() {
        sp.edit { putString(STORED_APPS, BackupContent.encodeApps(checkedList).toString()) }
        publishSelection()
        app.setAutoFreezeService()
    }

    val tags: MutableList<Pair<String, Int>> by lazy {
        mutableListOf<Pair<String, Int>>().apply {
            runCatching {
                val json = JSONArray(sp.getString(STORED_TAGS, null) ?: HFiles.read(tagsPath))
                for (i in 0 until json.length()) {
                    add(with(json.getJSONObject(i)) { getString(KEY_TAG) to getInt(KEY_ID) })
                }
            }.onFailure {
                add(app.getString(R.string.label_default) to 0)
            }
        }
    }

    fun saveTags() {
        sp.edit {
            putString(STORED_TAGS, BackupContent.encodeTags(tags).toString())
            putString(STORED_APPS, BackupContent.encodeApps(checkedList).toString())
        }
        publishSelection()
        app.setAutoFreezeService()
    }

    // The mutable library is owned by the main thread. Copy membership before dispatching work.
    fun backupSnapshot() = BackupContent(
        checkedList.map { AppInfo(it.packageName, it.pinned, it.whitelisted, it.tagIdList.toMutableList()) },
        tags.toList(),
        BackupContent.portableSettings(sp.all)
    )

    fun restoreBackup(content: BackupContent, appsJson: String, tagsJson: String) {
        // Collections and portable settings are published in one preferences transaction.
        val liveApps = checkedList
        val liveTags = tags
        sp.edit {
            putString(STORED_APPS, appsJson)
            putString(STORED_TAGS, tagsJson)
            BackupContent.settingKeys.forEach { remove(it) }
            content.settings.forEach { (key, value) ->
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Float -> putFloat(key, value)
                }
            }
        }
        liveApps.clear()
        liveApps.addAll(content.apps)
        liveTags.clear()
        liveTags.addAll(content.tags)
        publishSelection()
        com.aistra.hail.privacy.PrivacyRuntime.onSettingsRestored(app)
    }

    fun changeAppsSort(sort: String) = sp.edit { putString(SORT_BY, sort) }

    fun changeAppsFilter(filter: String, enabled: Boolean) = sp.edit { putBoolean(filter, enabled) }

    fun changeAppsRiskFilter(filter: AppRiskFilter) = sp.edit {
        putString(FILTER_RISK_LEVEL, filter.preferenceValue)
    }
}
