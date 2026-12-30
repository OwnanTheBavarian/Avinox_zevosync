package io.github.pr0zak.avinoxsync.integrations

import io.github.pr0zak.avinoxsync.integrations.HomeAssistant.Reading
import io.github.pr0zak.avinoxsync.integrations.HomeAssistant.Reply
import io.github.pr0zak.avinoxsync.integrations.HomeAssistant.Sensor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantTest {
    private val now = 1_800_000_000_000L
    private val latest = JSONObject(
        """{"battery_pct": 66, "battery_at": "2026-11-26T09:12:00Z", "odometer_km": 1200.5, "last_ride": {
            "start": "2026-11-26T08:00:00Z", "distance_km": 21.08, "moving_time_s": 4170, "ascent_m": 214.2,
            "battery_start": 99, "battery_end": 66, "battery_pct_per_km": 1.565, "avg_heart_rate": null, "avg_rider_power_w": 124, "avg_motor_power_w": 271}}""",
    )

    private fun values(latest: JSONObject?, reading: Reading?, battery: Int = -1, at: Long = 0, metric: Boolean = true) =
        HomeAssistant.sensors(latest, reading, battery, at, metric, now).associate { it.id to it.value }

    @Test fun values_of_the_last_ride_and_the_bike() {
        val v = values(latest, Reading(now - 60_000, true, 80, 1_234_567))
        assertEquals(66L, v["battery"])
        assertEquals(true, v["charging"])
        assertEquals(80L, v["charge_limit"])
        assertEquals(1234.6, v["odometer"])
        assertEquals("2026-11-26T09:12:00Z", v["last_reading"])
        assertEquals(21.08, v["ride_distance"])
        assertEquals(70L, v["ride_moving_time"])
        assertEquals(33L, v["ride_battery"])
        assertEquals(1.57, v["ride_battery_per_distance"])
        assertEquals(124L, v["ride_power"])
    }

    @Test fun a_merged_ride_gives_its_own_battery_use() {
        val merged = JSONObject(latest.toString()).apply { getJSONObject("last_ride").put("battery_used_pct", 51) }
        assertEquals(51L, values(merged, null)["ride_battery"])
    }

    @Test fun missing_values_are_unknown_and_not_zero() {
        val v = values(latest, null)
        assertTrue("ride_heart_rate" in v)
        assertNull(v["ride_heart_rate"])
        assertNull(v["charging"])
        assertNull(v["charge_limit"])
        assertEquals("from the last ride", 1200.5, v["odometer"])
        assertTrue(values(null, null).values.all { it == null })
    }

    @Test fun charging_is_unknown_when_the_reading_is_old() {
        assertNull(values(latest, Reading(now - HomeAssistant.CHARGING_MAX_AGE_MS - 1, true, 80, null))["charging"])
        assertEquals(80L, values(latest, Reading(now - 10 * HomeAssistant.CHARGING_MAX_AGE_MS, true, 80, null))["charge_limit"])
    }

    @Test fun charging_from_before_the_last_ride_is_unknown() {
        val end = java.time.Instant.parse("2026-11-26T09:12:00Z").toEpochMilli()
        fun charging(at: Long) = HomeAssistant.sensors(latest, Reading(at, true, 80, null), -1, 0, true, end + 60_000)
            .first { it.id == "charging" }.value
        assertNull(charging(end - 30 * 60_000))
        assertEquals(true, charging(end))
    }

    @Test fun a_battery_level_that_went_up_during_a_ride_is_not_a_use() {
        val up = JSONObject(latest.toString()).apply { getJSONObject("last_ride").put("battery_used_pct", -1).put("battery_pct_per_km", -0.4) }
        assertNull(values(up, null)["ride_battery"])
        assertNull(values(up, null)["ride_battery_per_distance"])
    }

    @Test fun battery_without_any_ride() {
        val v = values(null, null, battery = 42, at = 1_700_000_000_000)
        assertEquals(42L, v["battery"])
        assertEquals("2023-11-14T22:13:20Z", v["last_reading"])
        assertNull(v["ride_start"])
    }

    @Test fun battery_per_mile_has_its_own_name_unit_and_value() {
        fun of(metric: Boolean) = HomeAssistant.sensors(latest, null, -1, 0, metric, now).first { it.id == "ride_battery_per_distance" }
        assertEquals(2.52, of(false).value)
        assertEquals("%/mi", of(false).unit)
        assertNotEquals(of(true).definition, of(false).definition)
    }

    @Test fun a_reading_keeps_the_older_limit_and_odometer() {
        val old = Reading(1, false, 80, 5000)
        assertEquals(Reading(2, true, 80, 5000), Reading(2, true, null, null).over(old))
        assertEquals(old, Reading.of(old.json()))
        assertEquals(Reading(3, true, null, null), Reading.of(Reading(3, true, null, null).json()))
        assertNull(Reading.of(""))
    }

    @Test fun message_for_the_plugin() {
        val at = java.time.Instant.parse("2026-11-26T09:20:00Z").toEpochMilli()
        val m = HomeAssistant.message(JSONObject(latest.toString()).put("serial", "S1"), Reading(at, true, 80, 1_234_567, 98, 31), -1, 0)
        assertEquals("S1", m.getJSONObject("bike").getString("serial"))
        val s = m.getJSONObject("status")
        assertEquals("the newer of the two times", "2026-11-26T09:20:00Z", s.getString("at"))
        assertEquals(66, s.getInt("battery_pct"))
        assertEquals(true, s.get("charging"))
        assertEquals(98, s.getInt("battery_health_pct"))
        assertEquals(1234.567, s.getDouble("odometer_km"), 1e-9)
        val r = m.getJSONObject("last_ride")
        assertEquals(33, r.getInt("battery_used_pct"))
        assertEquals(4170.0, r.getDouble("moving_time_s"), 0.0)
        assertFalse("not known, so left out", r.has("avg_heart_rate"))
    }

    @Test fun message_clears_charging_when_the_reading_is_older_than_the_battery_level() {
        val old = Reading(java.time.Instant.parse("2026-11-26T07:00:00Z").toEpochMilli(), true, 80, null)
        val s = HomeAssistant.message(latest, old, -1, 0).getJSONObject("status")
        assertTrue(s.isNull("charging") && s.has("charging"))
        assertEquals(80, s.getInt("charge_limit_pct"))
    }

    @Test fun message_has_range_charging_and_totals() {
        val at = java.time.Instant.parse("2026-11-26T09:20:00Z").toEpochMilli()
        val live = io.github.pr0zak.avinoxsync.BikeBle.Live(66, true, "Eco", 20f, 20f, null, null, at = at, chargeLeftS = 5_400,
            chargeW = 180, ranges = listOf(io.github.pr0zak.avinoxsync.BikeBle.Range("Eco", 80, 120)))
        val totals = JSONObject("""{"rides": 95, "distance_km": 1500.5}""")
        val reading = Reading.of(Reading.of(live).json())!!
        val m = HomeAssistant.message(latest, reading, -1, 0, totals, at)
        val s = m.getJSONObject("status")
        assertEquals(180, s.getInt("charging_power_w"))
        assertEquals("2026-11-26T10:50:00Z", s.getString("charging_done_at"))
        assertEquals(80, s.getInt("range_eco_km"))
        assertTrue("the bike did not send it", s.isNull("range_trail_km"))
        assertEquals(95, m.getJSONObject("totals").getInt("rides"))
        assertEquals("2026-11-26T09:20:00Z", m.getJSONObject("totals").getString("at"))
        // At its limit the bike keeps saying 60 seconds.
        assertNull(Reading.of(live.copy(chargeLeftS = 60)).chargeLeftS)
        assertNull(Reading.of(live.copy(charging = false)).chargeW)
    }

    @Test fun range_goes_when_a_ride_ended_after_it_was_read() {
        val before = Reading(java.time.Instant.parse("2026-11-26T07:00:00Z").toEpochMilli(), false, 80, null, ranges = mapOf("eco" to 90))
        val s = HomeAssistant.message(latest, before, -1, 0).getJSONObject("status")
        assertTrue(s.has("range_eco_km") && s.isNull("range_eco_km"))
        val after = Reading(before.at + 1, false, null, null).over(before)
        assertTrue("not carried over", after.ranges.isEmpty())
    }

    @Test fun message_has_the_time_in_each_mode() {
        val ride = JSONObject(latest.toString()).apply {
            getJSONObject("last_ride").put("assist_seconds", JSONObject("""{"1": 600, "4": 30}""")).put("max_speed_kmh", 41.2)
        }
        val r = HomeAssistant.message(ride, null, -1, 0).getJSONObject("last_ride")
        assertEquals(listOf(0, 600, 0, 0, 30, 0), listOf("off", "eco", "trail", "turbo", "auto", "boost").map { r.getInt("time_${it}_s") })
        assertEquals(41.2, r.getDouble("max_speed_kmh"), 0.0)
        assertFalse(HomeAssistant.message(latest, null, -1, 0).getJSONObject("last_ride").has("time_eco_s"))
    }

    @Test fun message_without_rides_or_readings_is_empty() {
        assertEquals(setOf("format"), HomeAssistant.message(null, null, -1, 0).keySet())
        assertEquals(42, HomeAssistant.message(null, null, 42, 1_700_000_000_000).getJSONObject("status").getInt("battery_pct"))
    }

    @Test fun answers_of_the_plugin() {
        assertNull(HomeAssistant.pluginError(Reply(200, """{"ok": true, "taken": []}""")))
        assertEquals(HomeAssistant.NOT_KNOWN, HomeAssistant.pluginError(Reply(200, "")))
        assertTrue("status.at is missing" in HomeAssistant.pluginError(Reply(400, """{"ok": false, "error": "status.at is missing"}"""))!!)
        assertTrue("502" in HomeAssistant.pluginError(Reply(502, "<html>"))!!)
    }

    /** Answers like Home Assistant 2026.12 does. */
    private class Fake(val sensors: MutableMap<String, Any?> = mutableMapOf(), val removed: Boolean = false) {
        val calls = mutableListOf<String>()
        fun post(o: JSONObject): Reply {
            calls += o.getString("type")
            if (removed) return Reply(200, "")
            if (o.getString("type") == "register_sensor") {
                o.getJSONObject("data").let { sensors[it.getString("unique_id")] = it.get("state") }
                return Reply(201, """{"success": true}""")
            }
            val out = JSONObject()
            val a = o.getJSONArray("data")
            for (i in 0 until a.length()) {
                val s = a.getJSONObject(i)
                val id = s.getString("unique_id")
                assertFalse("only a registration has a name", s.has("name"))
                if (id in sensors) {
                    sensors[id] = s.get("state")
                    out.put(id, JSONObject().put("success", true))
                } else {
                    out.put(id, JSONObject().put("success", false).put("error", JSONObject().put("code", "not_registered")))
                }
            }
            return Reply(200, out.toString())
        }
    }

    private fun s(id: String, v: Any?, name: String = id) = Sensor(id, name, v, "mdi:bike")

    @Test fun new_sensors_are_added_and_later_only_updated() {
        val ha = Fake()
        val first = HomeAssistant.send(listOf(s("a", 1), s("b", null)), JSONObject(), ha::post)
        assertNull(first.error)
        assertEquals("a sensor without a value is not added", setOf("a"), ha.sensors.keys)
        ha.calls.clear()
        val second = HomeAssistant.send(listOf(s("a", null), s("b", 2)), first.registered, ha::post)
        assertNull(second.error)
        assertEquals(listOf("register_sensor", "update_sensor_states"), ha.calls)
        assertEquals(mapOf("a" to JSONObject.NULL, "b" to 2), ha.sensors.toMap())
        ha.calls.clear()
        HomeAssistant.send(listOf(s("a", 3), s("b", 4)), second.registered, ha::post)
        assertEquals(listOf("update_sensor_states"), ha.calls)
    }

    @Test fun a_changed_definition_is_sent_again() {
        val ha = Fake()
        val r = HomeAssistant.send(listOf(s("a", 1, "Per km")), JSONObject(), ha::post).registered
        ha.calls.clear()
        HomeAssistant.send(listOf(s("a", 1, "Per mile")), r, ha::post)
        assertEquals(listOf("register_sensor"), ha.calls)
    }

    @Test fun a_sensor_deleted_in_home_assistant_is_added_again() {
        val ha = Fake()
        val r = HomeAssistant.send(listOf(s("a", 1), s("b", 1)), JSONObject(), ha::post).registered
        ha.sensors.remove("a")
        assertNull(HomeAssistant.send(listOf(s("a", 2), s("b", 2)), r, ha::post).error)
        assertEquals(mapOf<String, Any?>("a" to 2, "b" to 2), ha.sensors.toMap())
    }

    @Test fun an_empty_answer_means_the_phone_was_removed() {
        assertEquals(HomeAssistant.NOT_KNOWN, HomeAssistant.send(listOf(s("a", 1)), JSONObject(), Fake(removed = true)::post).error)
        val known = JSONObject().put("a", s("a", 1).definition)
        assertEquals(HomeAssistant.NOT_KNOWN, HomeAssistant.send(listOf(s("a", 1)), known, Fake(removed = true)::post).error)
        assertEquals(HomeAssistant.NOT_KNOWN, HomeAssistant.send(listOf(s("a", 1)), known) { Reply(410, "") }.error)
    }

    @Test fun refused_values_and_server_errors_are_reported() {
        val known = JSONObject().put("a", s("a", 1).definition)
        assertTrue(HomeAssistant.send(listOf(s("a", 1)), known) { Reply(200, "{}") }.error!!.contains("did not accept"))
        assertTrue(HomeAssistant.send(listOf(s("a", 1)), JSONObject()) { Reply(200, "{}") }.error!!.contains("did not accept"))
        assertTrue(HomeAssistant.send(listOf(s("a", 1)), known) { Reply(200, "<html>") }.error!!.contains("not from Home Assistant"))
        assertTrue(HomeAssistant.send(listOf(s("a", 1)), known) { Reply(502, "x") }.error!!.contains("502"))
    }
}
