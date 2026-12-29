package io.github.pr0zak.avinoxsync.integrations

import android.content.Context
import android.os.Build
import io.github.pr0zak.avinoxsync.Address
import io.github.pr0zak.avinoxsync.BikeBle
import io.github.pr0zak.avinoxsync.BuildConfig
import io.github.pr0zak.avinoxsync.ConnectionTest.Outcome
import io.github.pr0zak.avinoxsync.Prefs
import io.github.pr0zak.avinoxsync.SecretStore
import io.github.pr0zak.avinoxsync.Units
import io.github.pr0zak.avinoxsync.store.LocalApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Shows the bike in Home Assistant as a device with sensors, through the
 * interface of Home Assistant's own phone app (its `mobile_app` integration).
 *
 * Adding the device needs a sign-in ([HomeAssistantSignIn]) or an access token,
 * once; neither is kept. Home Assistant answers with a webhook ID, and later requests need only that. The
 * ID works like a password, so it is in [SecretStore] and never in the log.
 */
object HomeAssistant {
    /** One sensor in Home Assistant. Without a [value] it is unknown there. */
    data class Sensor(
        val id: String,
        val name: String,
        val value: Any?,
        val icon: String,
        val unit: String? = null,
        val deviceClass: String? = null,
        val stateClass: String? = null,
        val binary: Boolean = false,
    ) {
        private val type get() = if (binary) "binary_sensor" else "sensor"

        /** Everything but the value. Home Assistant gets the sensor again when this changes. */
        val definition get() = listOf(type, name, icon, unit, deviceClass, stateClass).joinToString("|")

        fun registration(): JSONObject = update().put("name", name).apply {
            unit?.let { put("unit_of_measurement", it) }
            deviceClass?.let { put("device_class", it) }
            stateClass?.let { put("state_class", it) }
        }

        fun update(): JSONObject = JSONObject()
            .put("type", type).put("unique_id", id).put("state", value ?: JSONObject.NULL).put("icon", icon)
    }

    /** What the bike last reported over Bluetooth, kept until the next sync sends it. */
    data class Reading(val at: Long, val charging: Boolean, val chargeLimit: Int?, val odometerM: Long?) {
        fun json(): String = JSONObject().put("at", at).put("charging", charging)
            .putOpt("limit", chargeLimit).putOpt("odometer_m", odometerM).toString()

        /** This reading, with the limit and odometer of [old] where it has none. */
        fun over(old: Reading?) = copy(chargeLimit = chargeLimit ?: old?.chargeLimit, odometerM = odometerM ?: old?.odometerM)

        companion object {
            fun of(json: String): Reading? = runCatching {
                val o = JSONObject(json)
                Reading(
                    o.getLong("at"), o.getBoolean("charging"),
                    if (o.has("limit")) o.getInt("limit") else null,
                    if (o.has("odometer_m")) o.getLong("odometer_m") else null,
                )
            }.getOrNull()
        }
    }

    /** Whether the bike is charging is shown as unknown when the last reading is older than this. */
    internal const val CHARGING_MAX_AGE_MS = 60 * 60_000L

    /**
     * The sensors with their values, from [latest] (LocalApi.latest), the last
     * Bluetooth [reading] and the last battery level seen ([liveBattery] at [liveAt]).
     * Distances are metric: Home Assistant shows them in its own units.
     */
    internal fun sensors(
        latest: JSONObject?, reading: Reading?, liveBattery: Int, liveAt: Long, metric: Boolean, now: Long,
    ): List<Sensor> {
        val ride = latest?.optJSONObject("last_ride")
        fun num(o: JSONObject?, k: String): Double? = o?.optDouble(k)?.takeIf { it.isFinite() }
        fun whole(o: JSONObject?, k: String): Long? = num(o, k)?.let { Math.round(it) }
        fun time(o: JSONObject?, k: String): String? = o?.optString(k)?.takeIf { it.isNotEmpty() && !o.isNull(k) }
        fun round(v: Double, digits: Int): Double = Math.pow(10.0, digits.toDouble()).let { Math.round(v * it) / it }
        val noRides = latest == null && liveBattery in 0..100 && liveAt > 0
        val odometer = listOfNotNull(reading?.odometerM?.let { it / 1000.0 }, num(latest, "odometer_km")).maxOrNull()
        val perKm = num(ride, "battery_pct_per_km")
        // Only a merged ride has its battery use in the summary, as it may have been charged in the pause.
        val used = whole(ride, "battery_used_pct")
            ?: whole(ride, "battery_start")?.let { b0 -> whole(ride, "battery_end")?.let { b0 - it } }
        return listOf(
            Sensor("battery", "Battery", if (noRides) liveBattery.toLong() else whole(latest, "battery_pct"),
                "mdi:battery", "%", "battery", "measurement"),
            Sensor("charging", "Charging", reading?.takeIf { now - it.at in 0..CHARGING_MAX_AGE_MS }?.charging,
                "mdi:ev-station", deviceClass = "battery_charging", binary = true),
            Sensor("charge_limit", "Charge limit", reading?.chargeLimit?.toLong(), "mdi:battery-lock", "%"),
            Sensor("odometer", "Odometer", odometer?.let { round(it, 1) }, "mdi:counter", "km", "distance", "total_increasing"),
            Sensor("last_reading", "Last reading",
                if (noRides) java.time.Instant.ofEpochSecond(liveAt / 1000).toString() else time(latest, "battery_at"),
                "mdi:clock-outline", deviceClass = "timestamp"),
            Sensor("ride_start", "Last ride", time(ride, "start"), "mdi:bike", deviceClass = "timestamp"),
            Sensor("ride_distance", "Last ride distance", num(ride, "distance_km"), "mdi:map-marker-distance", "km", "distance"),
            Sensor("ride_moving_time", "Last ride moving time", num(ride, "moving_time_s")?.let { Math.round(it / 60) },
                "mdi:timer-outline", "min", "duration"),
            Sensor("ride_climb", "Last ride climb", num(ride, "ascent_m"), "mdi:elevation-rise", "m", "distance"),
            Sensor("ride_battery", "Last ride battery used", used, "mdi:battery-minus", "%"),
            Sensor("ride_battery_per_distance", if (metric) "Last ride battery per km" else "Last ride battery per mile",
                perKm?.let { round(if (metric) it else it * Units.KM_PER_MI, 2) },
                "mdi:battery-clock-outline", if (metric) "%/km" else "%/mi"),
            Sensor("ride_heart_rate", "Last ride heart rate", whole(ride, "avg_heart_rate"), "mdi:heart-pulse", "bpm"),
            Sensor("ride_power", "Last ride pedaling power", whole(ride, "avg_rider_power_w"), "mdi:lightning-bolt", "W", "power"),
            Sensor("ride_motor_power", "Last ride motor power", whole(ride, "avg_motor_power_w"), "mdi:engine", "W", "power"),
        )
    }

    /** An HTTP answer; [body] is empty when there was none. */
    internal data class Reply(val code: Int, val body: String)

    /** [error] is null when Home Assistant took the values; [registered] is what it has now. */
    internal data class Sent(val error: String?, val registered: JSONObject)

    internal const val NOT_KNOWN = "This phone was removed from Home Assistant."

    /**
     * Sends [sensors] to the webhook with [post]. A sensor not in [registered], or
     * changed since, is added first. One without a value is left out until it has one.
     */
    internal fun send(sensors: List<Sensor>, registered: JSONObject, post: (JSONObject) -> Reply): Sent {
        val known = JSONObject(registered.toString())
        fun failure(r: Reply): String? = when {
            r.code == 410 || (r.code in 200..299 && r.body.isBlank()) -> NOT_KNOWN
            r.code in 200..299 -> null
            else -> "Home Assistant answered HTTP ${r.code}."
        }
        fun add(s: Sensor): String? {
            val r = post(JSONObject().put("type", "register_sensor").put("data", s.registration()))
            failure(r)?.let { return it }
            // A sensor it does not accept gets 200 with "{}".
            if (r.code != 201) return "Home Assistant did not accept the sensor \"${s.name}\"."
            known.put(s.id, s.definition)
            return null
        }
        val (same, new) = sensors.filter { it.value != null || known.has(it.id) }
            .partition { known.optString(it.id) == it.definition }
        for (s in new) add(s)?.let { return Sent(it, known) }
        if (same.isEmpty()) return Sent(null, known)
        val r = post(JSONObject().put("type", "update_sensor_states").put("data", JSONArray(same.map { it.update() })))
        failure(r)?.let { return Sent(it, known) }
        val answers = runCatching { JSONObject(r.body) }.getOrNull() ?: return Sent("The answer is not from Home Assistant.", known)
        for (s in same) {
            val a = answers.optJSONObject(s.id)
            if (a?.optBoolean("success") == true) continue
            if (a?.optJSONObject("error")?.optString("code") != "not_registered") {
                return Sent("Home Assistant did not accept the sensor \"${s.name}\".", known)
            }
            known.remove(s.id)
            add(s)?.let { return Sent(it, known) }
        }
        return Sent(null, known)
    }

    // One run at a time, so a sync and "Send now" do not overwrite each other's list of sensors.
    private val lock = Mutex()

    fun connected(context: Context): Boolean =
        Prefs(context).haUrl.isNotEmpty() && SecretStore(context).get(SecretStore.HA_WEBHOOK) != null

    /** Keeps what the bike reports for the next [run]. */
    fun onLive(context: Context, live: BikeBle.Live) {
        val prefs = Prefs(context)
        prefs.haReading = Reading(live.at, live.charging, live.chargeLimit, live.odometerM).over(Reading.of(prefs.haReading)).json()
    }

    /** Sends the bike's and the last ride's values. Null when that worked, else what happened. */
    suspend fun run(context: Context): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            val prefs = Prefs(context)
            val hook = SecretStore(context).get(SecretStore.HA_WEBHOOK)
            if (prefs.haUrl.isEmpty() || hook == null) return@withLock "Not connected."
            val list = sensors(
                LocalApi(context).latest(prefs), Reading.of(prefs.haReading),
                prefs.lastLiveBattery, prefs.lastLiveAt, Units.metric, System.currentTimeMillis(),
            )
            val known = runCatching { JSONObject(prefs.haSensors) }.getOrDefault(JSONObject())
            val url = "${prefs.haUrl}/api/webhook/$hook"
            val error = request {
                val sent = send(list, known) { http(url, null, it) }
                prefs.haSensors = sent.registered.toString()
                sent.error
            }
            if (error == null) prefs.haSentAt = System.currentTimeMillis()
            prefs.haError = error.orEmpty()
            error
        }
    }

    /** Connects with an access [token] made in Home Assistant. It is used here only and not saved. */
    suspend fun connect(context: Context, address: String, token: String): Outcome = withContext(Dispatchers.IO) {
        check(token)?.let { return@withContext it }
        val base = Address.resolve(address)?.takeIf { it.isNotEmpty() } ?: return@withContext BAD_ADDRESS
        register(context, base, token)
    }

    /** Connects with the [code] of a sign-in on Home Assistant's page, and ends that sign-in again. */
    internal suspend fun connectWithCode(context: Context, base: String, clientId: String, code: String, verifier: String): Outcome =
        withContext(Dispatchers.IO) {
            var access: String? = null
            var refresh: String? = null
            val error = request {
                val r = form(
                    "$base/auth/token",
                    "grant_type" to "authorization_code", "code" to code, "client_id" to clientId, "code_verifier" to verifier,
                )
                val o = runCatching { JSONObject(r.body) }.getOrNull()
                access = o?.optString("access_token")?.takeIf { it.isNotEmpty() }
                refresh = o?.optString("refresh_token")?.takeIf { it.isNotEmpty() }
                if (r.code == 200 && access != null) null else "Home Assistant did not accept the sign-in (HTTP ${r.code})."
            }
            if (error != null) return@withContext Outcome(false, error)
            try {
                register(context, base, access!!)
            } finally {
                refresh?.let { t -> runCatching { form("$base/auth/revoke", "token" to t) } }
            }
        }

    /** Adds this phone's bike as a device and keeps the webhook ID. */
    private suspend fun register(context: Context, base: String, token: String): Outcome = lock.withLock {
        val prefs = Prefs(context)
        var hook: String? = null
        val error = request {
            val r = http("$base/api/mobile_app/registrations", token, registration(prefs.haDeviceId))
            if (r.code == 201) hook = runCatching { JSONObject(r.body).getString("webhook_id") }.getOrNull()
            tokenError(r.code) ?: when {
                r.code == 404 -> NO_MOBILE_APP
                hook == null -> "Home Assistant answered HTTP ${r.code}."
                else -> null
            }
        }
        if (error != null) return@withLock Outcome(false, error)
        SecretStore(context).put(SecretStore.HA_WEBHOOK, hook)
        prefs.haUrl = base
        prefs.haSensors = "{}"
        prefs.haSentAt = 0
        prefs.haError = ""
        Outcome(true, "Connected.")
    }

    /** Null when Home Assistant answers at [base], else what happened. */
    internal suspend fun reachable(base: String): String? = withContext(Dispatchers.IO) {
        request {
            // The list of ways to sign in: public, and only Home Assistant has it.
            val r = http("$base/auth/providers", null, null)
            when {
                r.code == 200 && runCatching { JSONObject(r.body).has("providers") }.getOrDefault(false) -> null
                r.code in 300..399 -> "The address leads to another one (HTTP ${r.code})."
                else -> "No Home Assistant at this address."
            }
        }
    }

    /**
     * Before connecting: checks the address, and the [token] when there is one. After: checks
     * that Home Assistant still knows this phone. Changes nothing there.
     */
    suspend fun test(context: Context, address: String, token: String): Outcome = withContext(Dispatchers.IO) {
        val hook = SecretStore(context).get(SecretStore.HA_WEBHOOK)
        val saved = Prefs(context).haUrl
        val error = if (hook != null && saved.isNotEmpty()) {
            request {
                // The answer holds the home's location. Only whether there is one is looked at.
                val r = http("$saved/api/webhook/$hook", null, JSONObject().put("type", "get_config"))
                when {
                    r.code == 410 || (r.code == 200 && r.body.isBlank()) -> NOT_KNOWN
                    r.code == 200 -> null
                    else -> "Home Assistant answered HTTP ${r.code}."
                }
            }
        } else {
            val base = Address.resolve(address)?.takeIf { it.isNotEmpty() } ?: return@withContext BAD_ADDRESS
            if (token.isEmpty()) {
                return@withContext reachable(base)?.let { Outcome(false, it) } ?: Outcome(true, "Home Assistant answers at this address.")
            }
            check(token)?.let { return@withContext it }
            request {
                val r = http("$base/api/config", token, null)
                val parts = runCatching { JSONObject(r.body).getJSONArray("components") }.getOrNull()
                tokenError(r.code) ?: when {
                    r.code != 200 -> "Home Assistant answered HTTP ${r.code}."
                    parts == null -> "The answer is not from Home Assistant."
                    (0 until parts.length()).none { parts.optString(it) == "mobile_app" } -> NO_MOBILE_APP
                    else -> null
                }
            }
        }
        if (error != null) Outcome(false, error)
        else Outcome(true, if (hook != null) "Home Assistant knows this phone." else "Home Assistant accepts the token.")
    }

    /** Stops sending. The device stays in Home Assistant until it is deleted there. */
    suspend fun disconnect(context: Context) = lock.withLock {
        SecretStore(context).put(SecretStore.HA_WEBHOOK, null)
        val prefs = Prefs(context)
        prefs.haSensors = "{}"
        prefs.haSentAt = 0
        prefs.haError = ""
    }

    internal val BAD_ADDRESS = Outcome(false, "The address is not an http or https address.")
    internal const val UNREACHABLE = "Home Assistant unreachable."
    private const val NO_MOBILE_APP = "The Mobile App integration is off in Home Assistant."

    private fun check(token: String): Outcome? = when {
        token.isEmpty() -> Outcome(false, "No token entered.")
        !SecretStore.isHeaderSafe(token) -> Outcome(false, "The token has spaces or characters a token does not have.")
        else -> null
    }

    private fun tokenError(code: Int) = if (code == 401 || code == 403) "Home Assistant refused the token." else null

    private fun registration(deviceId: String) = JSONObject()
        .put("app_id", BuildConfig.APPLICATION_ID)
        .put("app_name", "ZevoSync")
        .put("app_version", BuildConfig.VERSION_NAME)
        .put("device_id", deviceId)
        .put("device_name", "Avinox bike")
        .put("manufacturer", "Avinox")
        .put("model", "E-bike")
        .put("os_name", "Android")
        .put("os_version", Build.VERSION.RELEASE)
        .put("supports_encryption", false)

    private inline fun request(block: () -> String?): String? = try {
        block()
    } catch (e: IOException) {
        UNREACHABLE
    } catch (e: IllegalArgumentException) {
        "The address is not valid."
    }

    /** POST with [body] as JSON, GET without. */
    private fun http(url: String, token: String?, body: JSONObject?): Reply =
        send(url, token, "application/json", body?.toString())

    private fun form(url: String, vararg fields: Pair<String, String>): Reply =
        send(url, null, "application/x-www-form-urlencoded", fields.joinToString("&") { (k, v) -> "$k=${java.net.URLEncoder.encode(v, "UTF-8")}" })

    private fun send(url: String, token: String?, type: String, body: String?): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 15_000
        // A redirect could take the token or the webhook ID to another server.
        c.instanceFollowRedirects = false
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        return try {
            if (body != null) {
                val bytes = body.toByteArray()
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            Reply(code, stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
        } finally {
            c.disconnect()
        }
    }
}
