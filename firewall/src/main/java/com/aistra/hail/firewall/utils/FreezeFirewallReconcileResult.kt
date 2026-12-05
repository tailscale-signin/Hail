package com.aistra.hail.firewall.utils

/** Counts refer to package intent keys inspected in this pass, rather than distinct Android UIDs. */
data class FreezeFirewallReconcileResult(
    val checked: Int,
    val verified: Int,
    val pending: Int,
    val released: Int,
    val errors: Map<String, String>
) {
    val categories: Set<String> get() = FirewallFailureCategories.of(errors.values)
    val retryable: Set<String> get() = errors.filterValues { FirewallRetryPolicy.mayRetry(listOf(it)) }.keys
}
