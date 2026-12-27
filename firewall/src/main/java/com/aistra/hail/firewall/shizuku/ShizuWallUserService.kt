package com.aistra.hail.firewall.shizuku

import android.os.DeadObjectException
import android.os.Binder
import android.os.IBinder
import android.util.Log
import com.aistra.hail.firewall.daemon.SystemDaemon
import java.lang.reflect.Method
import kotlin.system.exitProcess

class ShizuWallUserService : IShizuWallUserService.Stub {

    constructor()

    @Volatile
    private var cachedService: Any? = null

    @Volatile
    private var cachedMethod: Method? = null

    @Volatile
    private var watchThread: Thread? = null
    private var ownerUid = -1
    private var watchBinder: IBinder? = null
    private var watchDeath: IBinder.DeathRecipient? = null

    override fun destroy() {
        val caller = Binder.getCallingUid()
        check(caller == 0 || caller == 2000 || caller == ownerUid) { "Unexpected firewall service caller" }
        SystemDaemon.expireForegroundLeases(true)
        exitProcess(0)
    }

    override fun setUidFirewallRule(chain: Int, uid: Int, rule: Int): String? =
        privileged { applyRule(chain, uid, rule) }

    override fun setUidFirewallRules(chain: Int, uids: IntArray, rules: IntArray): Array<String?> = privileged {
        require(uids.size == rules.size && uids.size <= 4096) { "Invalid firewall rule batch" }
        val results = arrayOfNulls<String>(uids.size)
        for (index in uids.indices) {
            results[index] = applyRule(chain, uids[index], rules[index])
        }
        results
    }

    override fun setForegroundUidLeases(chain: Int, uids: IntArray, expectedTask: String, expiresAt: Long): Array<String?> = privileged {
        require(uids.size <= 4096) { "Invalid foreground lease batch" }
        Array(uids.size) { applyRule(chain, uids[it], 0, expectedTask, expiresAt) }
    }

    override fun getForegroundTask(): String = privileged { SystemDaemon.foregroundTask() }

    override fun getUidFirewallRule(chain: Int, uid: Int): String = privileged { SystemDaemon.getUidRule(chain, uid) }

    override fun getUidFirewallRules(chains: IntArray, uids: IntArray): Array<String> = privileged {
        SystemDaemon.getUidRules(chains, uids)
    }

    override fun setUidFirewallRulesChecked(chains: IntArray, uids: IntArray, expected: IntArray, rules: IntArray): Array<String> = privileged {
        SystemDaemon.setUidRulesChecked(chains, uids, expected, rules)
    }

    override fun getFirewallCapabilities(): String = privileged { SystemDaemon.firewallCapabilities() }

    override fun getFirewallVerificationMetrics(): String = privileged { SystemDaemon.firewallVerificationMetrics() }

    override fun getFirewallSnapshot(): String = privileged { SystemDaemon.firewallSnapshot() }

    override fun getFirewallChainState(): String = privileged { SystemDaemon.firewallChainState() }

    override fun finishForegroundLeases(): String = privileged { SystemDaemon.finishForegroundLeases() }

    override fun resolvePackageUid(userId: Int, packageName: String): String = privileged {
        SystemDaemon.resolvePackageUid(userId, packageName)
    }

    override fun setFirewallChainEnabled(enabled: Boolean): String = privileged { SystemDaemon.setChainEnabled(enabled) }

    override fun startForegroundWatch(listener: IShizuWallForegroundListener?) = privileged {
        startWatch(listener, observeOnly = false)
    }

    override fun startForegroundObserver(listener: IShizuWallForegroundListener?) = privileged {
        startWatch(listener, observeOnly = true)
    }

    private fun startWatch(listener: IShizuWallForegroundListener?, observeOnly: Boolean) {
        if (listener == null) return
        stopWatch()
        val binder = listener.asBinder()
        val death = IBinder.DeathRecipient {
            stopWatch()
            SystemDaemon.expireForegroundLeases(true)
        }
        binder.linkToDeath(death, 0)
        watchBinder = binder
        watchDeath = death
        val thread = Thread {
            val emitter = SystemDaemon.ForegroundEmitter { value ->
                if (Thread.currentThread() != watchThread) return@ForegroundEmitter false
                try {
                    listener.onForegroundTask(value)
                    true
                } catch (t: Throwable) {
                    Log.w(TAG, "Foreground listener is gone", t)
                    false
                }
            }
            if (observeOnly) SystemDaemon.observeForegroundTask(emitter)
            else SystemDaemon.watchForegroundTask(emitter, false)
        }
        thread.isDaemon = true
        watchThread = thread
        thread.start()
    }

    override fun stopForegroundWatch() = privileged { stopWatch() }

    @Synchronized
    private fun stopWatch() {
        watchThread?.interrupt()
        watchThread = null
        watchDeath?.let { death ->
            try { watchBinder?.unlinkToDeath(death, 0) }
            catch (_: NoSuchElementException) { /* Binder death already removed this listener. */ }
        }
        watchBinder = null
        watchDeath = null
    }

    private inline fun <T> privileged(block: () -> T): T {
        val caller = Binder.getCallingUid()
        synchronized(this) {
            require(caller % 100000 >= 10000) { "An application caller is required" }
            if (ownerUid == -1) ownerUid = caller
            check(ownerUid == caller) { "Unexpected firewall service caller" }
        }
        val identity = Binder.clearCallingIdentity()
        return try { block() } finally { Binder.restoreCallingIdentity(identity) }
    }

    private fun applyRule(chain: Int, uid: Int, rule: Int, expectedTask: String? = null, expiresAt: Long = 0): String? {
        return try {
            val service = connectivityService() ?: return "connectivity service is unavailable"
            val method = ruleMethod() ?: return "setUidFirewallRule is unavailable"
            if (expectedTask != null) SystemDaemon.applyForegroundLease(service, method, chain, uid, expectedTask, expiresAt)
            else SystemDaemon.applyUidRule(service, method, chain, uid, rule)
            null
        } catch (t: Throwable) {
            var cause = t
            repeat(8) {
                val next = cause.cause
                if (next != null && next !== cause) cause = next
            }
            if (cause is DeadObjectException) {
                cachedService = null
                cachedMethod = null
            }
            Log.w(TAG, "setUidFirewallRule failed for uid $uid", cause)
            // Keep the typed stage/readback evidence on the outer exception.
            t.toString()
        }
    }

    private fun connectivityService(): Any? {
        cachedService?.let { return it }
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "connectivity") as? IBinder ?: return null
        val service = Class.forName("android.net.IConnectivityManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: return null
        cachedService = service
        return service
    }

    private fun ruleMethod(): Method? {
        cachedMethod?.let { return it }
        val method = runCatching {
            Class.forName("android.net.IConnectivityManager").getMethod(
                "setUidFirewallRule",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
        }.getOrNull() ?: return null
        cachedMethod = method
        return method
    }

    private companion object {
        const val TAG = "ShizuWallUserService"
    }
}
