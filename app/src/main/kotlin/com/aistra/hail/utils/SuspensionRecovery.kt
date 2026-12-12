package com.aistra.hail.utils

import kotlinx.coroutines.CancellationException

/** A fresh, current-user capability observation. UNKNOWN never authorizes another freeze method. */
internal enum class SuspensionCapability { ALLOWED, PROTECTED, USER_RESTRICTED, UNKNOWN }

internal enum class SuspensionObservation { SUSPENDED, UNSUSPENDED, NOT_INSTALLED, UNKNOWN }

internal class SuspensionFailure(
    val category: String,
    message: String,
    val mayUseRequestedDisable: Boolean = false,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

internal data class SuspensionRecoveryResult(
    val verified: Set<String>,
    val failures: Map<String, SuspensionFailure>,
    val retried: Set<String>
)

/**
 * Recover an OEM bulk-only incompatibility without replaying an uncertain mutation or changing
 * package policy. The platform still decides whether a target may be suspended. Only an explicit
 * refusal followed by a fresh, opposite-state readback can authorize a bounded singleton retry.
 */
internal object SuspensionRecovery {
    fun run(
        packages: List<String>,
        suspended: Boolean,
        capabilities: Map<String, SuspensionCapability>,
        write: (List<String>) -> Set<String>,
        observe: (String) -> SuspensionObservation,
        checkActive: () -> Unit = {},
        onRetry: (String) -> Unit = {}
    ): SuspensionRecoveryResult {
        require(packages.size in 1..64 && packages.distinct().size == packages.size)
        val verified = linkedSetOf<String>()
        val failures = linkedMapOf<String, SuspensionFailure>()
        val retried = linkedSetOf<String>()
        fun read(pkg: String): SuspensionObservation {
            checkActive()
            return try { observe(pkg) } catch (error: CancellationException) { throw error }
            catch (_: Exception) { SuspensionObservation.UNKNOWN }
        }
        fun reached(observed: SuspensionObservation) = observed ==
            if (suspended) SuspensionObservation.SUSPENDED else SuspensionObservation.UNSUSPENDED
        fun fail(pkg: String, category: String, detail: String, fallback: Boolean = false,
                 cause: Throwable? = null) {
            failures[pkg] = SuspensionFailure(category, detail, fallback, cause)
        }
        val writable = packages.filter { pkg ->
            val capability = capabilities[pkg] ?: SuspensionCapability.UNKNOWN
            when {
                !suspended -> true // Removing our suspension must not require permission to add one.
                capability == SuspensionCapability.USER_RESTRICTED -> {
                    fail(pkg, "USER_RESTRICTION", "Android user policy does not allow app suspension")
                    false
                }
                capability == SuspensionCapability.PROTECTED -> {
                    fail(pkg, "PROTECTED_PACKAGE", "Android reports this package cannot be suspended")
                    false
                }
                else -> true
            }
        }
        if (writable.isEmpty()) return SuspensionRecoveryResult(verified, failures, retried)
        checkActive()
        val refused = try {
            write(writable).also { response ->
                check(response.all(writable::contains)) { "Suspension response contains an unknown target" }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // A remote exception does not establish that Android made no change. Read, never replay.
            for (pkg in writable) {
                if (reached(read(pkg))) verified += pkg
                else fail(pkg, "MUTATION_UNCERTAIN", "Android suspension reply was uncertain; no retry was submitted", cause = error)
            }
            return SuspensionRecoveryResult(verified, failures, retried)
        }
        for (pkg in writable) {
            checkActive()
            var observation = read(pkg)
            if (reached(observation)) {
                verified += pkg
                continue
            }
            if (observation == SuspensionObservation.NOT_INSTALLED) {
                fail(pkg, "NOT_INSTALLED", "Package is no longer installed for this Android user")
                continue
            }
            if (observation == SuspensionObservation.UNKNOWN) {
                fail(pkg, "READBACK_UNAVAILABLE", "Android suspension state could not be read; no retry was submitted")
                continue
            }
            if (pkg !in refused) {
                fail(pkg, "READBACK_MISMATCH", "Android accepted suspension but its requested state was not verified")
                continue
            }
            val knownAllowed = capabilities[pkg] == SuspensionCapability.ALLOWED
            // Unknown capability is not evidence that bypassing an OEM or administrator refusal is safe.
            if (!knownAllowed && suspended) {
                fail(pkg, "CAPABILITY_UNKNOWN", "Android refused suspension and package policy could not be verified")
                continue
            }
            if (writable.size > 1) {
                checkActive()
                onRetry(pkg)
                retried += pkg
                val singleRefused = try {
                    write(listOf(pkg)).also { response ->
                        check(response.all { it == pkg }) { "Suspension retry contains an unknown target" }
                    }
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) {
                    if (reached(read(pkg))) verified += pkg
                    else fail(pkg, "MUTATION_UNCERTAIN", "Android singleton suspension reply was uncertain; no further retry was submitted", cause = error)
                    continue
                }
                observation = read(pkg)
                if (reached(observation)) {
                    verified += pkg
                    continue
                }
                if (observation == SuspensionObservation.UNKNOWN || observation == SuspensionObservation.NOT_INSTALLED) {
                    fail(pkg, "READBACK_UNAVAILABLE", "Android singleton suspension state could not be verified")
                    continue
                }
                if (pkg !in singleRefused) {
                    fail(pkg, "READBACK_MISMATCH", "Android accepted singleton suspension but its requested state was not verified")
                    continue
                }
            }
            fail(pkg, "SUSPENSION_REFUSED", "Android refused suspension after verifying this package is suspendable",
                fallback = suspended && knownAllowed && observation == SuspensionObservation.UNSUSPENDED)
        }
        return SuspensionRecoveryResult(verified, failures, retried)
    }
}
