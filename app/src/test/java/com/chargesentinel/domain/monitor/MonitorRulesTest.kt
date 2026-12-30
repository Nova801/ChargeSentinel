package com.chargesentinel.domain.monitor

import com.chargesentinel.domain.model.StationSnapshot
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun station(id: String = "100000001", free: Int = 1, distance: Double = 75.0) = StationSnapshot(
    qrNo = id,
    stationName = "同一充电地点",
    distanceMeters = distance,
    total = 10,
    used = 10 - free,
    disabled = 0,
    status = StationSnapshot.Status.NORMAL,
    fetchedAt = Instant.EPOCH,
)

class MonitorRulesTest {
    @Test
    fun increaseMatchesTheDesignTable() {
        val cases = listOf(0 to 0, 0 to 1, 0 to 2, 1 to 1, 1 to 2, 2 to 1, 1 to 0, 0 to 3)
        val expected = listOf(false, true, true, false, true, false, false, true)
        for ((index, transition) in cases.withIndex()) {
            val (before, after) = transition
            val comparator = StateComparator(AlertRule(notifyOnFirstQuery = false))
            assertTrue(comparator.compare(listOf(station(free = before))).isEmpty())
            assertEquals("$before → $after", expected[index], comparator.compare(listOf(station(free = after))).isNotEmpty())
        }
    }

    @Test
    fun firstValidObservationHonorsTheSettingAndChosenMode() {
        val first = StateComparator(AlertRule()).compare(listOf(station(free = 1))).single()
        assertNull(first.previousFree)
        assertEquals(1, first.currentFree)
        assertTrue(StateComparator(AlertRule()).compare(listOf(station(free = 0))).isEmpty())

        val threshold = StateComparator(AlertRule(mode = AlertMode.THRESHOLD, minFree = 3))
        assertTrue(threshold.compare(listOf(station(free = 1))).isEmpty())
        assertEquals(3, threshold.compare(listOf(station(free = 3))).single().currentFree)
        assertEquals(1, StateComparator(AlertRule(mode = AlertMode.FROM_FULL)).compare(listOf(station())).size)

        val disabled = StateComparator(AlertRule(notifyOnFirstQuery = false))
        assertTrue(disabled.compare(listOf(station().copy(status = StationSnapshot.Status.UNKNOWN))).isEmpty())
        assertTrue(disabled.compare(listOf(station(free = 2))).isEmpty())
        assertEquals(2, disabled.compare(listOf(station(free = 3))).single().previousFree)
    }

    @Test
    fun fullAndThresholdModesAlertOnlyOnCrossing() {
        val fromFull = StateComparator(AlertRule(mode = AlertMode.FROM_FULL, notifyOnFirstQuery = false))
        val threshold = StateComparator(AlertRule(mode = AlertMode.THRESHOLD, notifyOnFirstQuery = false, minFree = 2))
        val counts = listOf(0, 1, 2, 3, 2, 1, 2, 0, 3, 3)
        assertEquals(listOf(1, 3), counts.flatMap { fromFull.compare(listOf(station(free = it))) }.map { it.currentFree })
        assertEquals(listOf(2, 2, 3), counts.flatMap { threshold.compare(listOf(station(free = it))) }.map { it.currentFree })
    }

    @Test
    fun unknownMissingAndInvalidRowsDoNotResetTheBaseline() {
        val comparator = StateComparator(AlertRule())
        val initial = station(free = 2)
        assertEquals(1, comparator.compare(listOf(initial)).size)
        assertTrue(comparator.compare(listOf(initial.copy(status = StationSnapshot.Status.UNKNOWN))).isEmpty())
        assertTrue(comparator.compare(emptyList()).isEmpty())
        assertTrue(comparator.compare(listOf(initial.copy(used = -1), initial.copy(used = 10, disabled = 1))).isEmpty())
        assertTrue(comparator.compare(listOf(initial)).isEmpty())
        assertEquals(2, comparator.compare(listOf(station(free = 3))).single().previousFree)
    }

    @Test
    fun multipleStationsAreGroupedAndEachCanAlertAgainAfterBecomingFull() {
        val comparator = StateComparator(AlertRule())
        val a = station("100000001", free = 0)
        val b = station("100000002", free = 0)
        comparator.compare(listOf(a, b))
        val changed = listOf(a.copy(used = 9), b.copy(used = 8))
        assertEquals(listOf(a.qrNo, b.qrNo), comparator.compare(changed).map { it.station.qrNo })
        assertTrue(comparator.compare(changed).isEmpty())
        assertTrue(comparator.compare(listOf(a, b)).isEmpty())
        assertEquals(2, comparator.compare(changed).size)
    }

    @Test
    fun filtersIntersectAndDistinguishNoFavoriteFilterFromAnEmptyFavoriteSet() {
        val a = station("100000001", distance = 200.0)
        val b = station("100000002", distance = 201.0)
        val c = station("100000003", distance = 120.0)
        val stations = listOf(a, b, c)
        assertEquals(stations, FilterEngine.select(stations, MonitorFilter()))
        val filter = MonitorFilter(setOf(a.qrNo, b.qrNo), 200, setOf(a.qrNo, b.qrNo, c.qrNo))
        assertEquals(listOf(a), FilterEngine.select(stations, filter))
        assertTrue(FilterEngine.select(stations, filter.copy(favoriteIds = emptySet())).isEmpty())
        assertTrue(FilterEngine.select(stations, filter.copy(favoriteIds = setOf(c.qrNo))).isEmpty())
    }
}
