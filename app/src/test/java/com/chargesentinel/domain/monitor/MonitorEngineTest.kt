package com.chargesentinel.domain.monitor

import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure
import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure.Reason
import com.chargesentinel.domain.monitor.MonitorQueryResult.Success
import com.chargesentinel.data.session.AuthorizationState
import com.chargesentinel.data.session.ChargeSentinelState
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MonitorEngineTest {
    @Test
    fun blockedRateLimitPreventsManualQueriesAndNewSessions() {
        val ready = ChargeSentinelState(isRestoring = false, authorization = AuthorizationState.VERIFIED)
        assertTrue(ready.canQuery)
        assertTrue(ready.canStartMonitoring)
        val limited = ready.copy(retryNotBefore = Instant.parse("2026-12-31T00:00:00Z"))
        assertFalse(limited.canQuery)
        assertFalse(limited.canStartMonitoring)
        assertTrue(limited.canDeleteAuthorization)
    }

    @Test
    fun eachPollingIntervalHasTheExpectedCadence() = runTest {
        for (interval in listOf(60, 120, 300)) {
            val begin = currentTime
            val starts = mutableListOf<Long>()
            val result = MonitorEngine { currentTime }.run(MonitorConfig(interval, 30), query = {
                starts.add(currentTime - begin)
                if (starts.size == 4) Failure(Reason.AUTHORIZATION, "授权失效") else Success(listOf(station()))
            }, onUpdate = {})
            assertTrue(result is MonitorEnd.Rejected)
            assertEquals((0..3).map { it * interval * 1000L }, starts)
        }
    }
    @Test
    fun aQueryReturningAfterTheElapsedDeadlineCannotTriggerAnAlert() = runTest {
        var elapsed = 0L
        val updates = mutableListOf<MonitorUpdate>()
        val end = MonitorEngine { elapsed }.run(MonitorConfig(60, 1), query = {
            elapsed = 61_000L
            Success(listOf(station()))
        }, onUpdate = updates::add)
        assertEquals(MonitorEnd.Expired, end)
        assertEquals(listOf(MonitorUpdate.Querying), updates)
    }

    @Test
    fun persistentFailureWarnsOncePerStreakAndResetsWhenTheNetworkRecovers() {
        val tracker = MonitorFailureTracker()
        repeat(2) { assertFalse(tracker.shouldWarn()) }
        assertTrue(tracker.shouldWarn())
        repeat(5) { assertFalse(tracker.shouldWarn()) }
        tracker.onSuccess()
        repeat(2) { assertFalse(tracker.shouldWarn()) }
        assertTrue(tracker.shouldWarn())
    }

    @Test
    fun queriesImmediatelyAndWaitsTheFullIntervalAfterThePreviousRequestFinishes() = runTest {
        val starts = mutableListOf<Long>()
        var inFlight = 0
        val engine = MonitorEngine { currentTime }
        val run = async {
            engine.run(MonitorConfig(60, 3), query = {
                assertEquals(0, inFlight)
                inFlight++
                starts += currentTime
                try {
                    delay(10_000)
                    Success(listOf(station()))
                } finally {
                    inFlight--
                }
            }, onUpdate = {})
        }
        runCurrent()
        assertEquals(listOf(0L), starts)
        advanceUntilIdle()
        assertEquals(listOf(0L, 70_000L, 140_000L), starts)
        assertEquals(MonitorEnd.Expired, run.await())
    }

    @Test
    fun backsOffToTheCapAndResetsAfterSuccessWithoutLosingTheBaseline() = runTest {
        val updates = mutableListOf<MonitorUpdate>()
        val first = Success(listOf(station(free = 1)))
        val results = ArrayDeque<MonitorQueryResult>().apply {
            add(first)
            repeat(5) { add(Failure(Reason.NETWORK, "离线")) }
            add(first)
            add(Failure(Reason.SERVICE, "服务不可用"))
            add(Success(listOf(station(free = 2))))
            add(Failure(Reason.RATE_LIMITED, "限流"))
        }
        val finish = MonitorEngine { currentTime }.run(
            MonitorConfig(60, 120), { results.removeFirst() }, updates::add, retry = MonitorRetry(),
        )
        val failures = updates.filterIsInstance<MonitorUpdate.Failed>()
        assertEquals(listOf(120, 240, 480, 600, 600, 120, null), failures.map { it.retryInSeconds })
        assertEquals(MonitorEnd.Rejected(Failure(Reason.RATE_LIMITED, "限流")), finish)
        val changes = updates.filterIsInstance<MonitorUpdate.Refreshed>().map { it.changes.map { change -> change.currentFree } }
        assertEquals(listOf(listOf(1), emptyList<Int>(), listOf(2)), changes)
    }

    @Test
    fun manualRetryShortensTheBackoffWithoutRestartingTheSessionOrOverlappingRequests() = runTest {
        val retry = MonitorRetry()
        val starts = mutableListOf<Long>()
        val updates = mutableListOf<MonitorUpdate>()
        val failure = Failure(Reason.NETWORK, "连接中断")
        val results = ArrayDeque(listOf(Success(listOf(station(free = 1))), failure, failure, Success(listOf(station(free = 2)))))
        val session = launch {
            MonitorEngine { currentTime }.run(MonitorConfig(60, 10), query = {
                starts += currentTime
                results.removeFirst()
            }, onUpdate = updates::add, retry = retry)
        }

        advanceTimeBy(70_000)
        assertEquals(listOf(0L, 60_000L), starts)
        repeat(3) { retry.request() }
        runCurrent()
        advanceTimeBy(49_999)
        runCurrent()
        assertEquals(2, starts.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 60_000L, 120_000L), starts)
        assertEquals(listOf(120, 240), updates.filterIsInstance<MonitorUpdate.Failed>().map { it.retryInSeconds })

        advanceTimeBy(240_000)
        runCurrent()
        assertEquals(listOf(0L, 60_000L, 120_000L, 360_000L), starts)
        val recovered = updates.filterIsInstance<MonitorUpdate.Refreshed>().last().changes.single()
        assertEquals(1, recovered.previousFree)
        assertEquals(2, recovered.currentFree)
        session.cancelAndJoin()
    }

    @Test
    fun queuedRetryDoesNotRunAtOrAfterTheSessionDeadline() = runTest {
        val retry = MonitorRetry()
        var requests = 0
        val session = async {
            MonitorEngine { currentTime }.run(MonitorConfig(60, 1), query = {
                requests++
                Failure(Reason.NETWORK, "连接中断")
            }, onUpdate = {}, retry = retry)
        }
        advanceTimeBy(1000)
        retry.request()
        advanceUntilIdle()
        assertEquals(MonitorEnd.Expired, session.await())
        assertEquals(1, requests)
    }

    @Test
    fun disablingRetriesStopsImmediatelyForEachTerminalError() = runTest {
        for (reason in listOf(Reason.AUTHORIZATION, Reason.RATE_LIMITED, Reason.REJECTED)) {
            val updates = mutableListOf<MonitorUpdate>()
            val failure = Failure(reason, "查询被拒绝")
            val retry = MonitorRetry()
            val end = MonitorEngine { currentTime }.run(MonitorConfig(60, 3), { failure }, onUpdate = {
                updates.add(it)
                if (it is MonitorUpdate.Failed) retry.request()
            }, retry = retry)
            assertEquals(MonitorEnd.Rejected(failure), end)
            assertEquals(listOf(MonitorUpdate.Querying, MonitorUpdate.Failed(failure, null)), updates)
        }
        assertEquals(0L, currentTime)
    }

    @Test
    fun expiryCancelsAnInFlightQuery() = runTest {
        var cancelled = false
        val finish = MonitorEngine { currentTime }.run(MonitorConfig(60, 1), query = {
            try { awaitCancellation() } finally { cancelled = true }
        }, onUpdate = {})
        assertEquals(MonitorEnd.Expired, finish)
        assertEquals(60_000L, currentTime)
        assertTrue(cancelled)
    }

    @Test
    fun manualCancellationReleasesTheSessionAndRejectsOverlappingRuns() = runTest {
        val engine = MonitorEngine { currentTime }
        val config = MonitorConfig(60, 3)
        val updates = mutableListOf<MonitorUpdate>()
        var cancelled = false
        val session = launch {
            engine.run(config, query = {
                try { awaitCancellation() } finally { cancelled = true }
            }, onUpdate = updates::add)
        }
        runCurrent()
        val rejected = runCatching { engine.run(config, { error("overlapping query") }, {}) }
        assertTrue(rejected.exceptionOrNull() is IllegalStateException)
        advanceTimeBy(1000)
        session.cancelAndJoin()
        assertTrue(cancelled)
        assertEquals(listOf(MonitorUpdate.Querying), updates)
        val end = Failure(Reason.AUTHORIZATION, "授权失效")
        assertEquals(MonitorEnd.Rejected(end), engine.run(config, { end }, {}))
    }

    @Test
    fun comparesOnlyMatchingStationsAndKeepsTheUnfilteredSnapshotForTheDashboard() = runTest {
        val allowed = station()
        val excluded = station("100000002", distance = 500.0)
        val snapshot = listOf(allowed, excluded)
        val updates = mutableListOf<MonitorUpdate>()
        val engine = MonitorEngine { currentTime }
        val config = MonitorConfig(60, 1, filter = MonitorFilter(maxDistanceMeters = 100))
        assertEquals(MonitorEnd.Expired, engine.run(config, { Success(snapshot) }, updates::add))
        val success = updates.filterIsInstance<MonitorUpdate.Refreshed>().single()
        assertEquals(snapshot, success.stations)
        assertEquals(listOf(allowed.qrNo), success.changes.map { it.station.qrNo })
    }
}
