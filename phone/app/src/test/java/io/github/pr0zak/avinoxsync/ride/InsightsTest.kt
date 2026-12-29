package io.github.pr0zak.avinoxsync.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class InsightsTest {
    private val day = 86_400L
    private val utc = ZoneId.of("UTC")

    /** One sample a second from [t0]; [of] changes each from an easy, flat, pedaled start. */
    private fun ride(n: Int, t0: Long = 1_000_000, breaks: List<Pair<Long, Long>> = emptyList(), of: (Int, Sample) -> Sample): Ride {
        val s = (0 until n).map { i ->
            of(i, Sample(timestamp = t0 + i, speed = 18.0, cadence = 80.0, riderPower = 100.0, motorPower = 200.0, assist = 1, distanceKm = i * 0.005))
        }
        return Ride(1, t0, s.last().timestamp!!, 0.0, 0.0, "S", s, breaks = breaks)
    }

    private fun entry(i: Int, used: Int? = 20, km: Double = 10.0, up: Double = 100.0, serial: String = "S", start: Long = i * day, f: Insights.Figures = Insights.Figures()) =
        Insights.Entry(i.toLong(), serial, start, km, up, 3600, used, f)

    private fun card(me: Insights.Entry, past: List<Insights.Entry>, m: Insights.Measured = measured(me.figures), metric: Boolean = false) =
        Insights.points(me, m, past, metric)

    private fun measured(f: Insights.Figures, halves: Pair<Double, Double>? = null, modes: Insights.Modes? = null) =
        Insights.Measured(f, halves, modes, f.best.map { it?.let { 0L..1L } }, emptyList(), emptyList(), emptyList(), null)

    // ---- one ride

    @Test fun best_effort_is_the_highest_average_in_a_row() {
        val m = Insights.measure(ride(1500) { i, s -> if (i in 600 until 900) s.copy(riderPower = 250.0) else s })
        assertEquals(250.0, m.figures.best[0]!!, 1e-6)
        assertEquals(250.0, m.figures.best[1]!!, 1e-6)
        assertEquals((300 * 250 + 900 * 100) / 1200.0, m.figures.best[2]!!, 1e-6)
        assertEquals(1_000_600L..1_000_899L, m.bestAt[1])
    }

    @Test fun best_effort_does_not_run_across_the_pause_of_a_merged_ride() {
        // 200 s before and 200 s after a one-minute pause: neither is five minutes long.
        fun two(breaks: List<Pair<Long, Long>>) = Insights.measure(ride(400, breaks = breaks) { i, s -> if (i < 200) s else s.copy(timestamp = s.timestamp!! + 60) })
        val t = 1_000_000L
        assertNull(two(listOf(t + 199 to t + 260)).figures.best[1])
        // The same gap inside one recording is a stop, and counts as 0 W.
        assertEquals(100 * 240 / 300.0, two(emptyList()).figures.best[1]!!, 1e-6)
    }

    @Test fun a_ride_that_is_too_short_has_no_best() = assertEquals(listOf(null, null, null), Insights.measure(ride(20) { _, s -> s }).figures.best)

    @Test fun climbing_figures_count_pedaling_on_climbs_only() {
        val m = Insights.measure(ride(600) { i, s ->
            when {
                i < 200 -> s.copy(gradientPct = 5.0, cadence = if (i < 50) 50.0 else 80.0)
                i < 400 -> s.copy(gradientPct = 5.0, cadence = 0.0, riderPower = 0.0, motorPower = 0.0) // not pedaling
                else -> s.copy(cadence = 40.0)
            }
        })
        assertEquals(0.25, m.figures.lowCadence!!, 1e-9)
        assertEquals(1 / 3.0, m.figures.riderShare!!, 1e-9)
        assertEquals(listOf(1_000_000L..1_000_049L), m.slowClimbs)
        assertNull(Insights.measure(ride(600) { _, s -> s }).figures.lowCadence)
    }

    @Test fun second_half_is_compared_on_the_same_gradients() {
        // The climb is all in the second half; on the flat, power falls from 100 to 90 W.
        val m = Insights.measure(ride(2000) { i, s ->
            if (i >= 1400) s.copy(gradientPct = 6.0, riderPower = 250.0) else if (i >= 1000) s.copy(riderPower = 90.0) else s
        })
        assertEquals(-0.1, m.figures.secondHalf!!, 1e-9)
        assertEquals(1_001_000L..1_001_999L, m.secondHalfAt)
        // Nothing in common between the halves: no figure.
        assertNull(Insights.measure(ride(2000) { i, s -> if (i >= 1000) s.copy(gradientPct = 6.0) else s }).figures.secondHalf)
    }

    @Test fun assist_modes_are_compared_on_the_same_gradients() {
        // Turbo on 4 % and 10 %, Trail on 4 % only: the 10 % part does not count against Turbo.
        val m = Insights.measure(ride(900) { i, s ->
            when { i < 300 -> s.copy(assist = 2, gradientPct = 4.0, motorPower = 200.0)
                i < 600 -> s.copy(assist = 3, gradientPct = 4.0, motorPower = 300.0)
                else -> s.copy(assist = 3, gradientPct = 10.0, motorPower = 700.0) }
        })
        val x = m.modes!!
        assertEquals(2 to 3, x.low to x.high)
        assertEquals(1.5, x.highWhPerKm / x.lowWhPerKm, 1e-6)
        assertEquals(200 / 3600.0 / 0.005, x.lowWhPerKm, 1e-6)
        assertNull(Insights.measure(ride(900) { _, s -> s.copy(gradientPct = 5.0) }).modes)
    }

    @Test fun an_empty_ride_has_no_figures() {
        val m = Insights.measure(Ride(1, 0, 0, 0.0, 0.0, "S", emptyList()))
        assertEquals(Insights.Figures(), m.figures)
    }

    // ---- the card

    @Test fun battery_is_compared_for_distance_and_climb() {
        // 1 % per km and 1 % per 50 m, some rides a little over and some under.
        val past = (1..20).map { i -> val km = 8.0 + i; val up = 60.0 * (i % 5); entry(i, ((km + up / 50) * (1 + (i % 3 - 1) * 0.1)).toInt(), km, up) }
        val b = Insights.battery(past)!!
        assertEquals(30.0, b.expected(20.0, 500.0), 2.0)
        val p = card(entry(30, 60, 20.0, 500.0), past).single()
        assertTrue(p["title"].toString(), p["title"].toString().startsWith("60% battery used, usually "))
        assertEquals("drain", p["chart"])
        val band = p["band"] as Map<*, *>
        assertTrue(band["hi"] as Int in 28..36 && band["to"] as Int >= 60)
    }

    @Test fun later_rides_and_other_bikes_do_not_count_as_usual() {
        val past = (1..9).map { entry(it) } + (31..60).map { entry(it) } + (1..9).map { entry(100 + it, serial = "T", start = it * day) }
        val p = card(entry(20), past).single()
        assertEquals("20% battery used", p["title"])
        assertEquals("Range at this rate: about 30 miles", p["sub"])
        assertEquals("Comparing needs 10 earlier rides, 9 so far", p["note"])
        assertEquals("Range at this rate: about 50 km", card(entry(20), past, metric = true).single()["sub"])
    }

    @Test fun a_short_ride_is_not_compared() {
        val past = (1..20).map { entry(it) }
        assertEquals("Too short to compare", card(entry(30, 5, 3.0), past).single()["sub"])
        assertEquals(emptyList<Any>(), card(entry(30, null, 3.0), past))
    }

    @Test fun at_most_three_points_the_most_unusual_first_and_battery_always() {
        fun f(x: Double, hr: Double = 140.0) = Insights.Figures(listOf(400 * x, 200 * x, 100 * x), hr, 0.3 * x, 0.4 * x, -0.05)
        val past = (1..20).map { entry(it, 20, f = f(0.95 + (it % 5) * 0.025)) }
        val me = entry(30, 20, f = f(1.5, hr = 145.0))
        val p = card(me, past, measured(me.figures, modes = Insights.Modes(1, 10.0, 3, 15.0)))
        assertEquals(3, p.size)
        assertTrue(p.any { it["key"] == "battery" })
        assertTrue(p.none { it["key"] == "modes" }) // the least unusual gives way
        assertEquals("battery", p.last()["key"]) // as usual, so last
        // A ride like the others shows the battery and the assist modes.
        val calm = entry(30, 20, f = f(1.0))
        assertEquals(listOf("modes", "battery"), card(calm, past, measured(calm.figures, modes = Insights.Modes(1, 10.0, 3, 15.0))).map { it["key"] })
    }

    @Test fun best_is_against_the_90_days_before() {
        fun f(w: Double) = Insights.Figures(listOf(300.0, w, 100.0))
        val past = (1..10).map { entry(it, null, f = f(300.0)) } + (200..204).map { entry(it, null, f = f(180.0 + it - 200)) }
        val p = card(entry(210, null, f = f(200.0)), past).single()
        assertEquals("Best 5 minutes in 90 days", p["title"])
        assertEquals(listOf(200, 184), (p["bars"] as List<*>).map { (it as Map<*, *>)["value"] })
        assertEquals(emptyList<Any>(), card(entry(210, null, f = f(184.3)), past)) // the same number is not a best
    }

    // ---- trends

    @Test fun a_change_needs_ten_rides_and_more_than_noise() {
        assertNull(Insights.change(List(9) { it.toDouble() }, 3.0))
        assertEquals(true, Insights.change(List(12) { it * 2.0 }, 3.0)!!.up)
        assertEquals(false, Insights.change(List(12) { -it * 2.0 }, 3.0)!!.up)
        assertNull(Insights.change(List(12) { it * 0.1 }, 3.0)!!.up) // too small
        assertNull(Insights.change(listOf(0.0, 60.0, 0.0, 60.0, 0.0, 60.0, 0.0, 60.0, 30.0, 60.0, 0.0, 60.0), 3.0)!!.up) // noise
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun trends_for_a_range() {
        val now = LocalDate.of(2026, 6, 15).atTime(12, 0).atZone(utc).toEpochSecond()
        val rides = (0 until 40).map { i ->
            entry(i, 20, start = now - (400 - 10 * i) * day, f = Insights.Figures(listOf(300.0, 100.0 + i, 90.0), null, 0.35, 0.5, -0.05))
        } + entry(99, 1, km = 1.0, start = now - 9 * day)
        val t = Insights.trends(rides, "90", now, utc)
        assertEquals(9, t["rides"]) // the short ride is left out
        val all = Insights.trends(rides, "all", now, utc)
        val series = (all["series"] as List<Map<String, Any?>>).associateBy { it["key"] }
        assertNull(series["heart"]) // never recorded
        val best = series["best300"]!!
        assertEquals("139", best["value"])
        assertEquals("Recent average 133 W", best["status"])
        assertEquals(40, (best["points"] as List<*>).size)
        assertEquals(40, (best["line"] as List<*>).size)
        assertEquals("Steady", series["half"]!!["status"])
        assertEquals("−5", series["half"]!!["value"])
        // Every ride used the same, so from the eleventh on each one is as usual.
        assertEquals(30, (series["battery"]!!["points"] as List<*>).size)
        assertEquals("0", series["battery"]!!["value"])
        assertEquals(listOf(
            mapOf("name" to "Best 5 minutes", "text" to "Up from 106 to 133 W"),
            mapOf("name" to "Rider share of climbing, low cadence on climbs, second-half power, battery use", "text" to "Steady"),
        ), all["summary"])
        val weeks = t["weeks"] as Map<String, Any?>
        assertEquals(13, (weeks["weeks"] as List<*>).size)
        val none = Insights.trends(emptyList(), "all", now, utc)
        assertEquals(0, none["rides"])
        assertNull(none["weeks"])
    }

    @Test fun axes_are_round_and_hold_every_value() {
        for ((v, zero) in listOf(listOf(133.0, 151.0) to false, listOf(-8.0, 5.0) to true, listOf(40.0) to false, emptyList<Double>() to true, listOf(1.0, 980.0) to false)) {
            val a = Insights.axis(v, zero)
            val (lo, hi, step) = listOf("lo", "hi", "step").map { a[it] as Int }
            assertTrue(lo < hi && (hi - lo) % step == 0 && (hi - lo) / step <= 4 && hi - lo >= 10)
            assertTrue(v.all { it in lo.toDouble()..hi.toDouble() } && (!zero || 0 in lo..hi))
        }
    }

    @Test fun usual_is_the_middle_of_ten_or_more() {
        assertNull(Insights.usual(List(9) { 1.0 }))
        assertNotNull(Insights.usual(List(10) { 1.0 }))
        assertEquals(2.0..8.0, Insights.usual(List(11) { it.toDouble() }))
    }
}
