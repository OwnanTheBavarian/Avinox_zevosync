package io.github.pr0zak.avinoxsync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What the ride page's picker offers for rides with missing readings. */
class RideModesTest {
    private val none = JSONArray(listOf(JSONObject.NULL, JSONObject.NULL, JSONObject.NULL))

    private fun ride(vararg series: Pair<String, List<Number>>) = RideData(JSONObject().put("series", JSONObject().apply {
        listOf("speed_kmh", "altitude_m", "heart_rate", "gear", "battery_drain_pct_per_km", "assist", "lat", "lon").forEach { put(it, none) }
        put("t", JSONArray(listOf(100, 101, 102)))
        put("distance_km", JSONArray(listOf(0.0, 0.1, 0.2)))
        series.forEach { (k, v) -> put(k, JSONArray(v)) }
    }))

    @Test fun only_modes_with_readings_are_offered() {
        val d = ride("speed_kmh" to listOf(10, 11, 12), "altitude_m" to listOf(200, 201, 202), "assist" to listOf(1, 1, 2))
        assertEquals(listOf(MapMode.SPEED, MapMode.ASSIST, MapMode.ELEVATION), d.modes)
        assertNull(d.profile(MapMode.HR))
        assertNotNull(d.profile(MapMode.ASSIST))
    }

    @Test fun assist_needs_a_route_or_an_elevation_line() {
        assertEquals(listOf(MapMode.HR), ride("heart_rate" to listOf(120, 121, 122), "assist" to listOf(1, 1, 2)).modes)
        val withRoute = ride("assist" to listOf(1, 1, 2), "lat" to listOf(1.0, 1.1, 1.2), "lon" to listOf(2.0, 2.1, 2.2))
        assertEquals(listOf(MapMode.ASSIST), withRoute.modes)
    }

    @Test fun gear_0_is_no_reading() {
        assertEquals(emptyList<MapMode>(), ride("gear" to listOf(0, 0, 0)).modes)
        assertEquals(listOf(MapMode.GEAR), ride("gear" to listOf(0, 5, 6)).modes)
    }

    @Test fun a_ride_without_readings_offers_nothing() {
        assertEquals(emptyList<MapMode>(), ride().modes)
        assertEquals(emptyList<MapMode>(), RideData(JSONObject()).modes)
    }
}
