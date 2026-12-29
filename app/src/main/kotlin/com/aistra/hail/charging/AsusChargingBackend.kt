package com.aistra.hail.charging

import android.os.Build
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection

/** Only explicit, allowlisted ASUS controls; never disable SELinux or guess Binder transactions. */
internal object AsusChargingBackend {
    private const val NODE = "/sys/class/asuslib/bypass_stop_charging"
    // Firmware identification is diagnostic, not authorization to write.
    val firmwareProfile: String
        get() = if (AsusGlobalModeProfile.supports(Build.FINGERPRINT)) "AI2501 Android 16 / 36.0810.1810.96 (unverified)"
        else "AI2501 / Android ${Build.VERSION.SDK_INT} (qualification required)"
    val supportedDevice: Boolean
        get() = Build.MANUFACTURER.equals("asus", true) &&
            listOf(Build.MODEL, Build.DEVICE, Build.PRODUCT).any { it.contains("AI2501", true) } &&
            HPackages.myUserId == 0

    data class Identity(val fingerprint: String, val uid: Int, val generation: Long)
    fun identity(): Identity? {
        val connection = ShizukuConnection.state.value
        val uid = connection.uid ?: return null
        if (!supportedDevice || !connection.ready || uid !in listOf(0, 2000)) return null
        return Identity(Build.FINGERPRINT, uid, connection.generation)
    }

    private suspend fun run(script: String, expectedIdentity: Identity): String {
        check(identity() == expectedIdentity) { "Charging privilege changed" }
        val result = ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", script), 5_000)
        check(identity() == expectedIdentity) { "Charging privilege changed during operation" }
        check(result.exitCode == 0 && !result.timedOut && !result.truncated) {
            "ASUS charging command failed: exit=${result.exitCode}, timeout=${result.timedOut}, truncated=${result.truncated}"
        }
        return result.output.trim()
    }

    suspend fun observe(identity: Identity): ChargingObservation {
        val script = """
            if ls -1 /sys/class/asuslib 2>/dev/null | grep -qx bypass_stop_charging; then printf 'listed=1\n'; else printf 'listed=0\n'; fi
            if [ -e $NODE ]; then printf 'exists=1\n'; else printf 'exists=0\n'; fi
            if [ -r $NODE ]; then printf 'readable=1\n'; else printf 'readable=0\n'; fi
            v=unknown
            if [ -r $NODE ]; then v=${'$'}(cat $NODE 2>/dev/null) || v=unknown; fi
            printf 'node=%s\n' "${'$'}v"
            if [ -w $NODE ]; then printf 'writable=1\n'; else printf 'writable=0\n'; fi
            v=${'$'}(settings --user 0 get system pass_through 2>/dev/null) || v=unknown
            printf 'setting=%s\n' "${'$'}v"
            v=${'$'}(settings --user 0 get global ${AsusGlobalModeProfile.KEY} 2>/dev/null) || v=unknown
            printf 'global_mode=%s\n' "${'$'}v"
        """.trimIndent()
        val output = run(script, identity).lineSequence().mapNotNull {
            val pair = it.split('=', limit = 2)
            if (pair.size == 2) pair[0] to pair[1].trim() else null
        }.toMap()
        fun bit(key: String) = output[key]?.toIntOrNull()?.takeIf { it == 0 || it == 1 }
        return ChargingObservation(bit("node"), bit("writable") == 1, bit("setting"),
            bit("exists") == 1, bit("readable") == 1, output["node"], output["setting"],
            bit("global_mode"), output["global_mode"], bit("listed") == 1)
    }

    /** Bounded read-only inventory. Discovery never authorizes a new write endpoint. */
    suspend fun discover(identity: Identity): String {
        val observation = observe(identity)
        val script = """
            printf 'Shell identity: '; id
            printf '\nCharging-related sysfs names:\n'
            for d in /sys/class/asuslib /sys/class/power_supply /sys/class/typec /sys/class/power_supply/*; do
                if [ -d "${'$'}d" ]; then
                    printf '%s\n' "${'$'}d"
                    ls -1 "${'$'}d" 2>/dev/null | grep -Ei 'bypass|charg|battery|usb|port|pd|power|suspend' | head -n 20
                else printf '%s unavailable\n' "${'$'}d"; fi
            done | head -n 70
            printf '\nPower supply telemetry (read-only):\n'
            for d in /sys/class/power_supply/* /sys/class/typec/port*; do
                [ -d "${'$'}d" ] || continue
                for k in online current_max voltage_max power_role; do
                    [ -r "${'$'}d/${'$'}k" ] || continue
                    printf '%s=' "${'$'}d/${'$'}k"; cat "${'$'}d/${'$'}k" 2>/dev/null
                done
            done | head -n 40
            printf '\nCharging-related Binder services (inventory only):\n'
            service list 2>/dev/null | grep -Ei 'asus|charg|battery|health|power|gamegenie' | head -n 35
            printf '\nVendor HAL names (inventory only):\n'
            if command -v lshal >/dev/null 2>&1; then
                lshal 2>/dev/null | grep -Ei 'asus|charg|battery|health|power' | head -n 25
            fi
            printf '\nGame Genie package candidates:\n'
            pm list packages 2>/dev/null | grep -Ei 'asus.*(game|rog)|gamegenie' | head -n 20
        """.trimIndent()
        val inventory = try { run(script, identity) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { "Optional inventory failed: " + (error.message ?: "unknown") }
        return "${firmwareProfile}\nPrivilege UID: ${identity.uid}\n${observation.summary()}\n" +
            inventory + "\nInventory only; absent entries can also mean access denied. No hardware power path is proven."
    }

    /**
     * Read only narrowly named charging-mode attributes and settings. A differential
     * observation is evidence for investigation, never a new write authorization.
     */
    suspend fun differential(identity: Identity): Map<String, String> {
        val script = """
            for d in /sys/class/asuslib /sys/class/power_supply/*; do
                [ -d "${'$'}d" ] || continue
                for f in "${'$'}d"/*; do
                    [ -f "${'$'}f" ] && [ -r "${'$'}f" ] || continue
                    case "${'$'}{f##*/}" in
                        *bypass*|*pass_through*|*passthrough*|*charg*mode*|*charg*enable*|*charg*suspend*|input_suspend)
                            v=${'$'}(head -c 80 "${'$'}f" 2>/dev/null) || continue
                            printf 'sysfs:%s=%s\n' "${'$'}f" "${'$'}v"
                            ;;
                    esac
                done
            done | head -n 60
            for ns in system secure global; do
                settings --user 0 list "${'$'}ns" 2>/dev/null | grep -Ei '^(.*bypass.*|.*pass_through.*|.*passthrough.*|.*charg(e|ing).*mode.*)=' | head -n 20 |
                    while IFS= read -r line; do
                        printf 'settings:%s:%s\n' "${'$'}ns" "${'$'}line"
                    done
            done
            true
        """.trimIndent()
        return run(script, identity).lineSequence().mapNotNull { line ->
            val p = line.split('=', limit = 2)
            // Only short, scalar mode values; do not export arbitrary setting strings.
            if (p.size == 2 && p[0].length <= 220 &&
                p[1].matches(Regex("[-+]?[0-9]{1,10}|true|false|on|off|enabled|disabled", RegexOption.IGNORE_CASE)))
                p[0] to p[1] else null
        }.take(120).toMap()
    }

    /** Compare-and-set inside the privileged command; fresh readback is mandatory. */
    suspend fun set(endpoint: ChargingEndpoint, expected: Int, desired: Int, identity: Identity) {
        require(expected in 0..1 && desired in 0..1 && expected != desired)
        if (endpoint.experimental) check(AsusGlobalModeProfile.supports(identity.fingerprint)) {
            "ASUS global mode selector is not allowlisted for this firmware"
        }
        val script = when (endpoint) {
            ChargingEndpoint.ASUS_SYSFS ->
                """[ "${'$'}(cat $NODE 2>/dev/null)" = "$expected" ] && printf '%s\n' "$desired" > $NODE && [ "${'$'}(cat $NODE 2>/dev/null)" = "$desired" ]"""
            ChargingEndpoint.PASS_THROUGH ->
                """[ "${'$'}(settings --user 0 get system pass_through)" = "$expected" ] && settings --user 0 put system pass_through "$desired" && [ "${'$'}(settings --user 0 get system pass_through)" = "$desired" ]"""
            ChargingEndpoint.ASUS_GLOBAL_BYPASS_ZERO, ChargingEndpoint.ASUS_GLOBAL_BYPASS_ONE -> {
                val from = endpoint.raw(expected)
                val to = endpoint.raw(desired)
                """[ "${'$'}(settings --user 0 get global ${AsusGlobalModeProfile.KEY})" = "$from" ] && settings --user 0 put global ${AsusGlobalModeProfile.KEY} "$to" && [ "${'$'}(settings --user 0 get global ${AsusGlobalModeProfile.KEY})" = "$to" ]"""
            }
        }
        run(script, identity)
        check(observe(identity).value(endpoint) == desired) { "Charging state not confirmed" }
    }

    /**
     * Return to normal charging. ASUS does the same on unplug, often at the same moment, so
     * finding the mode already normal is success rather than a failed compare-and-set.
     */
    suspend fun release(endpoint: ChargingEndpoint, identity: Identity) {
        when (observe(identity).value(endpoint)) {
            0 -> return
            1 -> try { set(endpoint, 1, 0, identity) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Exception) { if (observe(identity).value(endpoint) != 0) throw error }
            else -> error("Native charging control unreadable")
        }
    }
}
