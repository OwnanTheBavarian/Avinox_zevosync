package io.github.pr0zak.avinoxsync.store

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** How merged rides are kept and listed. */
class MergesTest {
    private fun row(id: Long, serial: String = "S", b0: Int? = 80, b1: Int? = 70, moving: Int = 100, rider: Double? = 100.0) = RideRow(
        id = id, serial = serial, rideId = 100 + id, start = id * 1000, end = id * 1000 + 500, durationS = 500, rawSha256 = "x$id",
        sourceFile = null, parserVersion = 3, distanceKm = 5.0, ascentM = 10.0, descentM = 9.0, batteryStart = b0, batteryEnd = b1,
        odometerEndKm = 50.0 + id, maxSpeedKmh = 20.0 + id, avgRiderPowerW = rider, avgMotorPowerW = 200.0, maxHeartRate = null,
        avgHeartRate = null, riderEnergyKj = 30.0, movingTimeS = moving, avgSpeedKmh = 18.0, avgCadence = 60.0, maxRiderPowerW = 300.0,
        maxMotorPowerW = 400.0, assistSeconds = """{"1":10,"2":5}""", sampleCount = 500, storedCount = 500, hrCounts = "{}", fieldCounts = """{"cadence":100}""",
    )

    @Test fun merged_rides_are_one_and_the_rest_stay() {
        val l = Merges.arrange(listOf(row(1), row(2), row(3)), listOf(Merges.Group("S", listOf(102, 101))))
        assertEquals(listOf(3L, 1L), l.map { it.row.id }) // newest first, under the first part's id
        assertEquals(listOf(101L, 102L), l[1].parts.map { it.rideId })
        assertEquals(10.0, l[1].row.distanceKm, 0.0)
        assertEquals(1000L to 2500L, l[1].row.start to l[1].row.end)
    }

    @Test fun a_group_with_a_missing_ride_or_another_bike_is_left_out() {
        val rows = listOf(row(1), row(2, serial = "T"))
        assertEquals(2, Merges.arrange(rows, listOf(Merges.Group("S", listOf(101, 102)))).size)
        // A ride in two groups counts for the first only.
        val twice = Merges.arrange(listOf(row(1), row(2), row(3)), listOf(Merges.Group("S", listOf(101, 102)), Merges.Group("S", listOf(102, 103))))
        assertEquals(2, twice.size)
    }

    @Test fun rides_that_overlap_are_shown_separately() {
        val longer = row(1).copy(end = 2_200)
        assertEquals(2, Merges.arrange(listOf(longer, row(2)), listOf(Merges.Group("S", listOf(101, 102)))).size)
    }

    @Test fun averages_are_weighted_and_gaps_ignored() {
        val r = Merges.combine(listOf(row(1, moving = 300, rider = 100.0), row(2, moving = 100, rider = 200.0)))
        assertEquals(125.0, r.avgRiderPowerW!!, 1e-9)
        assertEquals(400, r.movingTimeS)
        assertEquals(22.0, r.maxSpeedKmh!!, 0.0)
        assertEquals(null, r.avgHeartRate)
        assertEquals(listOf(20, 10), org.json.JSONObject(r.assistSeconds).let { listOf(it.getInt("1"), it.getInt("2")) })
        assertEquals(100.0, Merges.combine(listOf(row(1), row(2, rider = null))).avgRiderPowerW!!, 1e-9)
    }

    @Test fun a_charge_counts_but_not_the_gauge_settling() {
        fun charged(end: Int?, start: Int?) = listOf(row(1, b1 = end), row(2, b0 = start)).let { ShownRide(it[0], it).chargedPct }
        assertEquals(25, charged(70, 95))
        assertEquals(0, charged(70, 71))
        assertEquals(0, charged(70, 69))
        assertEquals(0, charged(null, 90))
        assertEquals(0, charged(70, null))
        // A part without battery readings does not hide the charge around it.
        val three = listOf(row(1, b0 = 80, b1 = 60), row(2, b0 = null, b1 = null), row(3, b0 = 95, b1 = 75))
        assertEquals(35, ShownRide(three[0], three).chargedPct)
    }

    @Test fun json_from_a_backup_is_checked() {
        val g = listOf(Merges.Group("S", listOf(101, 102)))
        assertEquals(g, Merges.fromJson(JSONArray(Merges.toJson(g).toString())))
        val bad = """[5, {"serial":"S"}, {"serial":"S","rides":[1]}, {"serial":"S","rides":[1,1]}, {"serial":"S","rides":["a",2]}]"""
        assertEquals(emptyList<Merges.Group>(), Merges.fromJson(JSONArray(bad)))
        assertFalse(Merges.fromJson(JSONArray("[{\"serial\":\"S\",\"rides\":${(1..21).toList()}}]")).isNotEmpty())
        assertEquals(emptyList<Merges.Group>(), Merges.fromJson(null))
    }
}
