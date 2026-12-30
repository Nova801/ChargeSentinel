package com.chargesentinel.domain.monitor

internal class MonitorFailureTracker {
    private var consecutiveFailures = 0

    /** An ongoing failure streak produces one warning. A successful query starts a new streak. */
    fun shouldWarn(): Boolean = ++consecutiveFailures == 3

    fun onSuccess() {
        consecutiveFailures = 0
    }
}
