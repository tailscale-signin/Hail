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
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher

object ShizukuUserServiceManager {

    private const val TAG = "ShizukuUserService"
    private const val BIND_TIMEOUT_MS = 10_000L

    private const val SERVICE_REVISION = 7
    private val SERVICE_VERSION = BuildConfig.VERSION_CODE * 100 + SERVICE_REVISION

    private val lock = Mutex()

    @Volatile
    private var service: IShizuWallUserService? = null

    private val generation = AtomicLong()
    private val previousServices = CopyOnWriteArrayList<IShizuWallUserService>()
    private val _availability = MutableStateFlow(false)
    val availability: StateFlow<Boolean> = _availability

    init {
        // No service is cached on first access. A sticky callback can be posted to main
        // after an off-main obtain() has already started binding, invalidating that bind
        // even though the Shizuku server has not changed. Only later arrivals invalidate.
        Shizuku.addBinderReceivedListener { invalidate() }
        Shizuku.addBinderDeadListener { invalidate() }
    }

    private fun invalidate() {
        service?.let { previousServices.addIfAbsent(it) }
        service = null
        _availability.value = false
        ForegroundTaskWatcher.invalidateShizuku()
        generation.incrementAndGet()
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

    suspend fun obtain(): IShizuWallUserService? = try {
        obtainForFirewall()
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        null
    }

    /** Return the reason to this caller without bypassing pending helper lease restoration. */
    internal suspend fun obtainForFirewall(): IShizuWallUserService {
        if (!authorized()) {
            _availability.value = false
            error("Shizuku binder or permission is unavailable")
        }
        if (previousServices.isEmpty()) alive()?.let { _availability.value = true; return it }
        return lock.withLock {
            val bound = alive() ?: bind()?.also { service = it }
            if (bound == null) {
                _availability.value = false
                error("Shizuku user service could not bind or was invalidated")
            }
            val ready = retirePreviousLeases(bound)
            _availability.value = ready
            check(ready) { "Previous helper foreground restoration is pending; new writes are paused" }
            bound
        }
    }

    /** A replacement Shizuku server must not strand a still-live older helper lease. */
    private fun retirePreviousLeases(current: IShizuWallUserService): Boolean {
        for (previous in previousServices.toList()) {
            val binder = previous.asBinder()
            if (binder == current.asBinder() || !runCatching { binder.pingBinder() }.getOrDefault(false)) {
                previousServices.remove(previous)
                continue
            }
            if (runCatching { previous.finishForegroundLeases() == "OK" }.getOrDefault(false)) {
                runCatching { previous.stopForegroundWatch() }
                previousServices.remove(previous)
            } else {
                Log.w(TAG, "Previous helper foreground restoration is pending; new writes are paused")
                return false
            }
        }
        return true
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
        var connectedService: IShizuWallUserService? = null
        val bindFailure = java.util.concurrent.atomic.AtomicReference<Exception?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (generation.get() != expectedGeneration || continuation?.isActive != true || !authorized()) return
                val bound = binder
                    ?.takeIf { runCatching { it.pingBinder() }.getOrDefault(false) }
                    ?.let { IShizuWallUserService.Stub.asInterface(it) }
                if (bound != null) {
                    try {
                        bound.asBinder().linkToDeath({
                            if (service?.asBinder() == bound.asBinder()) invalidate()
                        }, 0)
                    } catch (failure: Exception) {
                        bindFailure.set(failure)
                        continuation?.takeIf { it.isActive }?.resume(null)
                        return
                    }
                }
                service = bound
                connectedService = bound
                continuation?.takeIf { it.isActive }?.resume(bound)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (service === connectedService && connectedService != null) invalidate()
            }
        }

        val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { pending ->
                continuation = pending
                try {
                    Shizuku.bindUserService(args, connection)
                } catch (cancelled: java.util.concurrent.CancellationException) {
                    pending.cancel(cancelled)
                } catch (failure: Exception) {
                    bindFailure.set(failure)
                    Log.w(TAG, "bindUserService failed", failure)
                    if (pending.isActive) pending.resume(null)
                }
            }
        }
        continuation = null

        if (bound == null) {
            runCatching { Shizuku.unbindUserService(args, connection, false) }
            bindFailure.get()?.let { failure ->
                _availability.value = false
                throw IllegalStateException("Shizuku user service bind failed [SHIZUKU_BIND_EXCEPTION]: ${failure.javaClass.simpleName}", failure)
            }
            _availability.value = false
            if (generation.get() != expectedGeneration) {
                error("Shizuku server changed during helper binding [SHIZUKU_BIND_INVALIDATED]")
            }
            Log.w(TAG, "user service did not bind within ${BIND_TIMEOUT_MS}ms")
            error("Shizuku user service unavailable within ${BIND_TIMEOUT_MS}ms [SHIZUKU_BIND_TIMEOUT]")
        }
        return bound
    }
}
