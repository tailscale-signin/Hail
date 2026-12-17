package com.aistra.hail.charging

import android.os.Build
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection

/** Only explicit, allowlisted ASUS controls; never disable SELinux or guess Binder transactions. */
internal object AsusChargingBackend {
    private const val NODE = "/sys/class/asuslib/bypass_stop_charging"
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
            "ASUS charging command rejected or result unavailable"
        }
        return result.output.trim()
    }

    suspend fun observe(identity: Identity): ChargingObservation {
        val script = """
            v=unknown
            if [ -r $NODE ]; then v=${'$'}(cat $NODE 2>/dev/null) || v=unknown; fi
            printf 'node=%s\n' "${'$'}v"
            if [ -w $NODE ]; then printf 'writable=1\n'; else printf 'writable=0\n'; fi
            v=${'$'}(settings --user 0 get system pass_through 2>/dev/null) || v=unknown
            printf 'setting=%s\n' "${'$'}v"
        """.trimIndent()
        val output = run(script, identity).lineSequence().mapNotNull {
            val pair = it.split('=', limit = 2)
            if (pair.size == 2) pair[0] to pair[1].trim() else null
        }.toMap()
        fun bit(key: String) = output[key]?.toIntOrNull()?.takeIf { it == 0 || it == 1 }
        return ChargingObservation(bit("node"), bit("writable") == 1, bit("setting"))
    }

    /** Compare-and-set inside the privileged command; fresh readback is mandatory. */
    suspend fun set(endpoint: ChargingEndpoint, expected: Int, desired: Int, identity: Identity) {
        require(expected in 0..1 && desired in 0..1 && expected != desired)
        val script = when (endpoint) {
            ChargingEndpoint.ASUS_SYSFS ->
                """[ "${'$'}(cat $NODE 2>/dev/null)" = "$expected" ] && printf '%s\n' "$desired" > $NODE && [ "${'$'}(cat $NODE 2>/dev/null)" = "$desired" ]"""
            ChargingEndpoint.PASS_THROUGH ->
                """[ "${'$'}(settings --user 0 get system pass_through)" = "$expected" ] && settings --user 0 put system pass_through "$desired" && [ "${'$'}(settings --user 0 get system pass_through)" = "$desired" ]"""
        }
        run(script, identity)
        check(observe(identity).value(endpoint) == desired) { "Charging state not confirmed" }
    }
}
