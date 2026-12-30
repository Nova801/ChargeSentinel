package com.chargesentinel.domain.monitor

import com.chargesentinel.domain.model.StationSnapshot
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

internal data class MonitorConfig(
    val intervalSeconds: Int,
    val durationMinutes: Int,
    val filter: MonitorFilter = MonitorFilter(),
    val alert: AlertRule = AlertRule(),
) {
    init {
        require(intervalSeconds >= 60)
        require(durationMinutes > 0)
    }
}

internal sealed interface MonitorQueryResult {
    data class Success(val stations: List<StationSnapshot>) : MonitorQueryResult
    data class Failure(val reason: Reason, val message: String, val retryNotBefore: Instant? = null) : MonitorQueryResult {
        enum class Reason(val retryable: Boolean) {
            NETWORK(true), SERVICE(true), INVALID_DATA(true),
            AUTHORIZATION(false), RATE_LIMITED(false), REJECTED(false),
        }
    }
}

internal sealed interface MonitorUpdate {
    data object Querying : MonitorUpdate
    data class Refreshed(val stations: List<StationSnapshot>, val changes: List<AvailabilityChange>) : MonitorUpdate
    data class Failed(val error: MonitorQueryResult.Failure, val retryInSeconds: Int?) : MonitorUpdate
}

internal sealed interface MonitorEnd {
    data object Expired : MonitorEnd
    data class Rejected(val error: MonitorQueryResult.Failure) : MonitorEnd
}

internal class MonitorRetry {
    private val signals = Channel<Unit>(Channel.CONFLATED)

    fun request() { signals.trySend(Unit) }

    fun clear() { signals.tryReceive() }

    suspend fun awaitWithin(millis: Long): Boolean = withTimeoutOrNull(millis) {
        signals.receive()
        true
    } ?: false
}

internal class MonitorEngine(private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val sessionLock = Mutex()

    /** Cancel the calling coroutine to stop polling and cancel the in-flight query. */
    suspend fun run(
        config: MonitorConfig,
        query: suspend () -> MonitorQueryResult,
        onUpdate: (MonitorUpdate) -> Unit,
        retry: MonitorRetry? = null,
    ): MonitorEnd {
        check(sessionLock.tryLock()) { "A monitor session is already running" }
        try {
            val durationMillis = config.durationMinutes * 60_000L
            val deadline = elapsedMillis() + durationMillis
            return withTimeoutOrNull(durationMillis) {
                poll(config, deadline, query, onUpdate, retry)
            } ?: MonitorEnd.Expired
        } finally {
            sessionLock.unlock()
        }
    }

    private suspend fun poll(
        config: MonitorConfig,
        deadline: Long,
        query: suspend () -> MonitorQueryResult,
        onUpdate: (MonitorUpdate) -> Unit,
        retry: MonitorRetry?,
    ): MonitorEnd {
        val comparator = StateComparator(config.alert)
        val maxBackoff = maxOf(config.intervalSeconds, 600)
        var waitSeconds = config.intervalSeconds
        while (elapsedMillis() < deadline) {
            retry?.clear()
            val startedAt = elapsedMillis()
            onUpdate(MonitorUpdate.Querying)
            val result = query()
            currentCoroutineContext().ensureActive()
            if (elapsedMillis() >= deadline) break
            when (result) {
                is MonitorQueryResult.Success -> {
                    val selected = FilterEngine.select(result.stations, config.filter)
                    onUpdate(MonitorUpdate.Refreshed(result.stations, comparator.compare(selected)))
                    waitSeconds = config.intervalSeconds
                }
                is MonitorQueryResult.Failure -> {
                    if (!result.reason.retryable) {
                        onUpdate(MonitorUpdate.Failed(result, retryInSeconds = null))
                        return MonitorEnd.Rejected(result)
                    }
                    waitSeconds = (waitSeconds * 2L).coerceAtMost(maxBackoff.toLong()).toInt()
                    onUpdate(MonitorUpdate.Failed(result, retryInSeconds = waitSeconds))
                }
            }
            val automaticAt = elapsedMillis() + waitSeconds * 1000L
            val nextDeadline = minOf(automaticAt, deadline)
            if (result is MonitorQueryResult.Failure && retry != null) {
                if (retry.awaitWithin(nextDeadline - elapsedMillis())) {
                    val retryAt = minOf(startedAt + MANUAL_RETRY_INTERVAL_MILLIS, deadline)
                    delay(retryAt - elapsedMillis())
                    if (retryAt == deadline) return MonitorEnd.Expired
                    continue
                }
            } else {
                delay(nextDeadline - elapsedMillis())
            }
            if (automaticAt >= deadline) return MonitorEnd.Expired
        }
        return MonitorEnd.Expired
    }

    private companion object {
        const val MANUAL_RETRY_INTERVAL_MILLIS = 60_000L
    }
}
