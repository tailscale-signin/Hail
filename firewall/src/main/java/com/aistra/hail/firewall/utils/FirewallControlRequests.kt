package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import com.aistra.hail.firewall.model.Profile
import org.json.JSONObject

/**
 * The latest accepted user command, separate from verified rule ownership. A toggle is resolved
 * once, at admission. Replaying this record after process death therefore cannot invert it twice.
 * All writes compare the request identity so completion of older work cannot erase a newer tap.
 */
internal object FirewallControlRequests {
    private const val KEY_ID = "manual_firewall_control_id_v1"
    private const val KEY_ENABLED = "manual_firewall_control_enabled_v1"
    private const val KEY_BOOT = "manual_firewall_control_boot_v1"
    private const val KEY_SOURCE = "manual_firewall_control_source_v1"
    private const val KEY_TOGGLE = "manual_firewall_control_toggle_v1"
    private const val KEY_PROFILE_ID = "manual_firewall_control_profile_id_v1"
    private const val KEY_PROFILE_JSON = "manual_firewall_control_profile_json_v1"

    data class Request(val id: Long, val enabled: Boolean, val boot: Int,
        val source: FirewallControlTrace.Source?, val toggle: Boolean,
        val profileId: String? = null, val profileJson: String? = null)

    /** Admission and completion both change this identity, even when On stays On. */
    fun changed(key: String?): Boolean = key == KEY_ID

    @Synchronized fun pending(prefs: SharedPreferences): Request? {
        val id = prefs.getLong(KEY_ID, 0)
        if (id <= 0 || !prefs.contains(KEY_ENABLED)) return null
        val source = prefs.getString(KEY_SOURCE, null)?.let { name ->
            FirewallControlTrace.Source.entries.firstOrNull { it.name == name }
        }
        return Request(id, prefs.getBoolean(KEY_ENABLED, false), prefs.getInt(KEY_BOOT, -1),
            source, prefs.getBoolean(KEY_TOGGLE, false), prefs.getString(KEY_PROFILE_ID, null),
            prefs.getString(KEY_PROFILE_JSON, null))
    }

    fun hasPendingProfile(prefs: SharedPreferences): Boolean = pending(prefs)?.let {
        it.profileId != null || it.profileJson != null
    } == true

    @Synchronized fun admit(prefs: SharedPreferences, requested: Boolean?, boot: Int, now: Long,
        source: FirewallControlTrace.Source?, profile: Profile? = null): Request {
        require(profile == null || (requested == true && profile.id.isNotBlank())) {
            "A profile activation requires an explicit On request and a profile identity"
        }
        val previous = pending(prefs)
        val enabled = requested ?: !(previous?.enabled ?: ManualFirewallState.intent(prefs))
        val request = Request(maxOf(now, (previous?.id ?: 0) + 1, 1), enabled, boot, source, requested == null,
            profile?.id, profile?.toJson()?.toString())
        try {
            check(write(prefs.edit(), request).commit()) { "Could not persist firewall control [POLICY_STORE_FAILED]" }
        } catch (failure: Exception) {
            // SharedPreferences commits memory before disk and may return false afterward.
            // Restore the previous admission in memory as well as attempting the disk rollback;
            // otherwise an unqueued candidate can keep the controller alive indefinitely.
            try {
                check((previous?.let { write(prefs.edit(), it) } ?: clear(prefs.edit())).commit()) {
                    "Could not restore the previous firewall request [POLICY_STORE_FAILED]"
                }
            } catch (rollback: Exception) {
                if (rollback !== failure) failure.addSuppressed(rollback)
            }
            throw failure
        }
        return request
    }

    fun admit(context: Context, prefs: SharedPreferences, requested: Boolean?,
        source: FirewallControlTrace.Source?, profile: Profile? = null): Request {
        prepareForBoot(context, prefs)
        return admit(prefs, requested, currentBoot(context), SystemClock.elapsedRealtimeNanos(), source, profile)
    }

    /** Decode only when executing; reading intent never parses or exposes the profile inventory. */
    fun profile(request: Request): Profile? {
        if (request.profileId == null && request.profileJson == null) return null
        require(request.enabled && !request.toggle && !request.profileId.isNullOrBlank() && request.profileJson != null) {
            "Saved profile activation is incomplete"
        }
        val json = JSONObject(request.profileJson)
        require(json.opt("id") is String && json.opt("id") == request.profileId)
        for (key in listOf("name", "mode", "appModes")) require(json.opt(key) is String)
        require(json.opt("showSystem") is Boolean)
        require(json.opt("createdAt") is Long || json.opt("createdAt") is Int)
        val packages = json.getJSONArray("packages")
        for (index in 0 until packages.length()) {
            val key = packages.opt(index)
            require(key is String && key.isNotBlank())
        }
        return Profile.fromJson(json)
    }

    /** A malformed activation must never become an ordinary On for the previous selection. */
    @Synchronized fun rejectProfile(prefs: SharedPreferences, request: Request): Boolean {
        if ((request.profileId == null && request.profileJson == null) || pending(prefs)?.id != request.id) return false
        // No policy mutation has started. Preserve the base intent left by preceding work and
        // every ownership/recovery record; only this unusable command is rejected.
        check(clear(prefs.edit()).commit()) { "Could not reject invalid profile control [POLICY_STORE_FAILED]" }
        return true
    }

    /** A returned operation receipt is an attempt, including an honest pending/failed result. */
    @Synchronized fun complete(prefs: SharedPreferences, request: Request): Boolean {
        if (pending(prefs)?.id != request.id) return false
        // Keep the accepted intent even if an older in-flight operation wrote its own intent.
        check(clear(prefs.edit()).putBoolean(ManualFirewallState.KEY_INTENT, request.enabled).commit()) {
            "Could not acknowledge firewall control [POLICY_STORE_FAILED]"
        }
        return true
    }

    fun prepareForBoot(context: Context, prefs: SharedPreferences) {
        prepareForBoot(prefs, currentBoot(context), ManualFirewallState.autoStartAllowed(context, prefs))
    }

    /** Across reboot, the existing auto-start policy decides whether an unfinished On resumes. */
    @Synchronized internal fun prepareForBoot(prefs: SharedPreferences, boot: Int, autoStart: Boolean) {
        val request = pending(prefs) ?: return
        if (boot < 0 || request.boot < 0 || boot == request.boot) return
        if (request.enabled && autoStart && (request.profileId != null || request.profileJson != null)) {
            // The accepted profile may not have reached selection storage before the reboot.
            // Preserve its exact payload; enabling the previous selection would replay a different action.
            check(write(prefs.edit(), request.copy(boot = boot)).commit()) {
                "Could not reconcile profile control boot [POLICY_STORE_FAILED]"
            }
            return
        }
        check(clear(prefs.edit()).putBoolean(ManualFirewallState.KEY_INTENT, request.enabled && autoStart).commit()) {
            "Could not reconcile firewall control boot [POLICY_STORE_FAILED]"
        }
    }

    private fun currentBoot(context: Context): Int =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    private fun clear(edit: SharedPreferences.Editor): SharedPreferences.Editor = edit
        .remove(KEY_ID).remove(KEY_ENABLED).remove(KEY_BOOT).remove(KEY_SOURCE).remove(KEY_TOGGLE)
        .remove(KEY_PROFILE_ID).remove(KEY_PROFILE_JSON)

    private fun write(edit: SharedPreferences.Editor, request: Request): SharedPreferences.Editor = edit
        .putLong(KEY_ID, request.id).putBoolean(KEY_ENABLED, request.enabled).putInt(KEY_BOOT, request.boot)
        .putString(KEY_SOURCE, request.source?.name).putBoolean(KEY_TOGGLE, request.toggle)
        .apply {
            if (request.profileId != null || request.profileJson != null) {
                putString(KEY_PROFILE_ID, request.profileId)
                putString(KEY_PROFILE_JSON, request.profileJson)
            } else {
                remove(KEY_PROFILE_ID)
                remove(KEY_PROFILE_JSON)
            }
        }
}
