package io.github.pr0zak.avinoxsync.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.ZoneOffset

/** Several recordings of one outing as one ride. */
class MergeTest {
    /** [n] seconds from [start]; battery one % lower every 100 s, energy counter starting at [kj0]. */
    private fun part(id: Long, start: Long, n: Int, battery: Int, kj0: Double = 0.0) = Ride(
        id, start, start + n, 10.0, 5.0, "SER",
        (0 until n).map { i ->
            Sample(timestamp = start + i, speed = 18.0, cadence = 70.0, riderPower = 150.0, distanceKm = i * 0.005,
                riderEnergyKj = kj0 + i * 0.1, batteryPct = battery - i / 100, latitude = 38.9 + i * 1e-5, longitude = -94.6)
        },
    )

    private val a = part(7, 1_000, 600, 80)
    private val b = part(8, 5_000, 400, 75, kj0 = 60.0)

    @Test fun distance_and_energy_run_on_and_times_stay() {
        val m = Merge.of(listOf(b, a)) // any order
        assertEquals(7L, m.rideId)
        assertEquals(1_000L to 5_400L, m.start to m.end)
        assertEquals(listOf(1_600L to 5_000L), m.breaks)
        assertEquals(a.distanceKm + b.distanceKm, m.distanceKm, 1e-9)
        assertEquals(20.0, m.ascentM, 0.0)
        assertEquals(1_000, m.samples.size)
        m.samples.zipWithNext { x, y -> assert(y.distanceKm >= x.distanceKm && y.riderEnergyKj >= x.riderEnergyKj) }
        // The second part's counter started at 60 kJ, from the first.
        assertEquals(59.9 + 39.9, RideStats.summarize(m).riderEnergyKj!!, 1e-6)
        assertEquals(80 to 72, m.batteryStart to m.batteryEnd)
    }

    @Test fun one_ride_is_itself() = assertSame(a, Merge.of(listOf(a)))

    @Test fun drain_goes_on_after_a_charge() {
        val charged = part(8, 5_000, 600, 95) // 74 % at the end of the first part
        val m = Merge.of(listOf(a, charged))
        val (x, y) = RideStats.stored(m).partition { it.timestamp!! < 5_000 }
        val d = Merge.drain(listOf(x, y))
        assertEquals(m.samples.size, d.perKm.size)
        assertEquals(2 * Drain.of(a.samples).measuredPct, d.measuredPct)
        assertNull(d.perKm[600]) // the second part's first %, not measured yet
        val last = d.stretches.last()
        assertEquals(true, (last["i0"] as Long) >= 600 && (last["t0"] as Long) >= 4_000 && (last["km0"] as Double) > a.distanceKm)
    }

    @Test fun fit_timer_stops_in_the_pause() {
        val whole = Fit.of(Merge.of(listOf(a, b)), ZoneOffset.UTC)!!
        val plain = Fit.of(Merge.of(listOf(a, b)).copy(breaks = emptyList()), ZoneOffset.UTC)!!
        // Two more timer events (stop, start): a header byte, time, event and type each.
        assertEquals(plain.size + 2 * 7, whole.size)
    }

    @Test fun a_pause_lies_between_the_samples_and_not_only_the_headers() {
        // The first part's last sample is 2 s past its end, the second's first is 1 s before its start.
        val late = a.copy(samples = a.samples + a.samples.last().copy(timestamp = 1_602))
        val early = b.copy(samples = listOf(b.samples[0].copy(timestamp = 4_999)) + b.samples)
        assertEquals(listOf(1_602L to 4_999L), Merge.of(listOf(late, early)).breaks)
        // No time in between, or no samples after it: no pause.
        assertEquals(emptyList<Any>(), Merge.of(listOf(a, part(8, 1_600, 10, 74).let { p -> p.copy(samples = p.samples.map { it.copy(timestamp = it.timestamp!! - 5) }) })).breaks)
        assertEquals(emptyList<Any>(), Merge.of(listOf(a, b.copy(samples = emptyList()))).breaks)
    }

    @Test fun meters_between_positions() {
        assertEquals(1112.0, Merge.meters(38.90 to -94.6, 38.91 to -94.6), 1.0)
        assertEquals(0.0, Merge.meters(38.9 to -94.6, 38.9 to -94.6), 0.0)
    }
}
