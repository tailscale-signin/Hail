package com.aistra.hail.firewall.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.content.pm.PackageManager
import android.util.Log
import com.aistra.hail.firewall.BuildConfig
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicLong

object ShizukuUserServiceManager {

    private const val TAG = "ShizukuUserService"
    private const val BIND_TIMEOUT_MS = 10_000L

    private const val SERVICE_REVISION = 5
    private val SERVICE_VERSION = BuildConfig.VERSION_CODE * 100 + SERVICE_REVISION

    private val lock = Mutex()

    @Volatile
    private var service: IShizuWallUserService? = null

    private val generation = AtomicLong()

    init {
        Shizuku.addBinderReceivedListenerSticky { service = null; generation.incrementAndGet() }
        Shizuku.addBinderDeadListener { service = null; generation.incrementAndGet() }
    }

    private val args by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShizuWallUserService::class.java.name)
        )
            .daemon(true)
            .processNameSuffix("uidfw")
            .debuggable(BuildConfig.DEBUG)
            .version(SERVICE_VERSION)
    }

    suspend fun obtain(): IShizuWallUserService? {
        if (!authorized()) return null
        alive()?.let { return it }
        return lock.withLock {
            alive() ?: bind()?.also { service = it }
        }
    }

    fun peek(): IShizuWallUserService? = alive()

    private fun alive(): IShizuWallUserService? =
        service?.takeIf { authorized() && runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }

    private fun authorized(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private suspend fun bind(): IShizuWallUserService? {
        val expectedGeneration = generation.get()
        var continuation: CancellableContinuation<IShizuWallUserService?>? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (generation.get() != expectedGeneration || continuation?.isActive != true || !authorized()) return
                val bound = binder
                    ?.takeIf { runCatching { it.pingBinder() }.getOrDefault(false) }
                    ?.let { IShizuWallUserService.Stub.asInterface(it) }
                service = bound
                continuation?.takeIf { it.isActive }?.resume(bound)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }

        val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { pending ->
                continuation = pending
                try {
                    Shizuku.bindUserService(args, connection)
                } catch (t: Throwable) {
                    Log.w(TAG, "bindUserService failed", t)
                    if (pending.isActive) pending.resume(null)
                }
            }
        }
        continuation = null

        if (bound == null) {
            runCatching { Shizuku.unbindUserService(args, connection, false) }
            Log.w(TAG, "user service did not bind within ${BIND_TIMEOUT_MS}ms")
        }
        return bound
    }
}
