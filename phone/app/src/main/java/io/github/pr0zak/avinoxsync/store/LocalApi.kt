package io.github.pr0zak.avinoxsync.store

import android.content.Context
import io.github.pr0zak.avinoxsync.Prefs
import io.github.pr0zak.avinoxsync.ride.Drain
import io.github.pr0zak.avinoxsync.ride.HrZones
import io.github.pr0zak.avinoxsync.ride.Fit
import io.github.pr0zak.avinoxsync.ride.Merge
import io.github.pr0zak.avinoxsync.ride.Py
import io.github.pr0zak.avinoxsync.ride.RideStats
import io.github.pr0zak.avinoxsync.ride.RideSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The rides on this phone as the JSON the screens and the dashboard read
 * (`/api/rides`, `/api/rides/{id}`, `/api/latest`, `/api/hr-zones`). Built from the `rides` table and, for one
 * ride's charts and map, from its raw file.
 */
class LocalApi(context: Context, private val store: LocalStore = LocalStore(context)) {
    private val dao = store.db.rides()
    private val merges = Merges(store)
    private val insights = RideInsights(store)

    /** Every ride, newest first and merged ones as one, as `/api/rides` lists them. */
    suspend fun rides(): List<JSONObject> = withContext(Dispatchers.IO) {
        merges.shown().map { json(summary(it)) as JSONObject }
    }

    /** The rows behind [rides], merged ones as one. */
    suspend fun rows(): List<RideRow> = merges.shown().map { it.row }

    /** One ride as a FIT activity file: (file name, bytes); null when missing or unreadable. */
    suspend fun fit(id: Long): Pair<String, ByteArray>? = withContext(Dispatchers.IO) {
        val s = merges.shown(id) ?: return@withContext null
        val row = s.row
        val r = merges.read(s) ?: return@withContext null
        val bytes = Fit.of(r) ?: return@withContext null
        "zevosync-${RideStats.iso(row.start).take(10)}-${row.rideId}.fit" to bytes
    }

    /**
     * One ride's file as the bike recorded it, or each file of a merged ride: (file name, bytes);
     * null when one is missing. The names leave the serial out.
     */
    suspend fun raw(id: Long): List<Pair<String, ByteArray>>? = withContext(Dispatchers.IO) {
        merges.shown(id)?.parts?.map { row ->
            val bytes = runCatching { store.rawFile(row.rawSha256).readBytes() }.getOrNull() ?: return@withContext null
            "zevosync-${RideStats.iso(row.start).take(10)}-${row.rideId}.proto" to bytes
        }
    }

    /** One ride with its track, series and battery drain, as `/api/rides/{id}`; null when missing or unreadable. */
    suspend fun ride(id: Long): JSONObject? = withContext(Dispatchers.IO) {
        val s = merges.shown(id) ?: return@withContext null
        val r = merges.read(s) ?: return@withContext null
        val stored = RideStats.stored(r)
        val d = if (r.breaks.isEmpty()) Drain.of(stored) else {
            // Each sample belongs to the part that had started by then.
            val starts = r.breaks.map { it.second }
            val of = stored.groupBy { x -> starts.count { x.timestamp!! >= it } }
            Merge.drain((0..starts.size).map { of[it].orEmpty() })
        }
        val series = RideStats.series(stored).also { it["battery_drain_pct_per_km"] = d.perKm }
        val out = summary(s)
        // Cadence is averaged over pedaling, which the parts' summaries do not count.
        if (s.merged) out["avg_cadence"] = RideStats.summarize(r).avgCadence?.let { Py.roundInt(it) }
        out["track"] = RideStats.track(stored)
        out["series"] = series
        out["drain"] = linkedMapOf(
            "stretches" to d.stretches, "measured_pct" to d.measuredPct, "measured_km" to d.measuredKm,
        )
        json(out) as JSONObject
    }

    /** The ride's insights card, `{points: [...]}` (`/api/rides/{id}/insights`); null when missing or unreadable. */
    suspend fun insights(id: Long, metric: Boolean): JSONObject? =
        insights.card(id, metric)?.let { json(linkedMapOf("points" to it)) as JSONObject }

    /** The trends over "90" days, this "year" or "all" time (`/api/trends`). */
    suspend fun trends(range: String, metric: Boolean): JSONObject = json(insights.trends(range, metric)) as JSONObject

    /**
     * Heart-rate zone bounds (bpm where zones 2..5 start): from the Max HR
     * setting, else the highest heart rate in the stored rides; empty when
     * neither is known.
     */
    suspend fun hrBounds(prefs: Prefs): List<Int> = withContext(Dispatchers.IO) {
        val max = prefs.hrMax.takeIf { it > 0 } ?: observedMaxHr()
        if (max == null || max <= 0) emptyList() else HrZones.bounds(max).map { it.toInt() }
    }

    /** Highest heart rate in any stored ride, or null. */
    suspend fun observedMaxHr(): Int? = withContext(Dispatchers.IO) {
        dao.rides().mapNotNull { row -> // merging changes no heart rate
            runCatching { JSONObject(row.hrCounts).keys().asSequence().mapNotNull { it.toIntOrNull() }.maxOrNull() }.getOrNull()
        }.maxOrNull()
    }

    /**
     * The bike's last known state, as `/api/latest`: the newest ride's end,
     * or the live Bluetooth battery reading when that is newer. Null when
     * there are no rides.
     */
    suspend fun latest(prefs: Prefs): JSONObject? = withContext(Dispatchers.IO) {
        val shown = merges.shown()
        val newest = shown.firstOrNull() ?: return@withContext null
        val row = newest.row
        val endMs = row.end * 1000
        val live = prefs.lastLiveBattery in 0..100 && prefs.lastLiveAt > endMs
        val liveAt = RideStats.iso(prefs.lastLiveAt / 1000)
        val summary = summary(newest)
        // The dashboard's "Phone" card: this phone's own last sync.
        val lastSync = if (prefs.lastSyncAt > 0) linkedMapOf(
            "at" to RideStats.iso(prefs.lastSyncAt / 1000),
            "mode" to "bike",
            "message" to prefs.lastResult.substringAfter(" — "),
            "failed" to 0, "sent" to 0, "already_sent" to 0, "rides_on_phone" to shown.size,
        ) else null
        json(linkedMapOf(
            "last_sync" to lastSync,
            "as_of" to RideStats.iso(row.end),
            "serial" to row.serial,
            "battery_pct" to if (live) prefs.lastLiveBattery.toLong() else row.batteryEnd?.toLong(),
            "battery_source" to if (live) "live" else "last_ride",
            "battery_at" to if (live) liveAt else RideStats.iso(row.end),
            "odometer_km" to summary["odometer_end_km"],
            "last_ride" to summary,
        )) as JSONObject
    }

    /**
     * All rides of the bike with the newest ride, added up, and each one's start, distance,
     * climb and moving time in `ride_list`; null without rides.
     */
    suspend fun totals(): JSONObject? = withContext(Dispatchers.IO) {
        val shown = merges.shown()
        val serial = shown.firstOrNull()?.row?.serial ?: return@withContext null
        val rows = shown.map { it.row }.filter { it.serial == serial }
        JSONObject()
            .put("rides", rows.size)
            .put("distance_km", Py.round(rows.sumOf { it.distanceKm }, 2))
            .put("climb_m", Py.round(rows.sumOf { it.ascentM }, 1))
            .put("moving_time_s", rows.sumOf { it.movingTimeS.toLong() })
            // The plugin takes no longer list, and would refuse the whole message.
            .putOpt("ride_list", rows.takeIf { it.size <= MAX_RIDE_LIST }?.let { list ->
                JSONArray(list.map {
                    JSONObject().put("start", RideStats.iso(it.start)).put("distance_km", Py.round(it.distanceKm, 2))
                        .put("climb_m", Py.round(it.ascentM, 1)).put("moving_time_s", it.movingTimeS)
                })
            })
    }

    private fun summary(s: ShownRide): LinkedHashMap<String, Any?> {
        val out = summary(s.row)
        if (!s.merged) return out
        out["merged"] = s.parts.map { linkedMapOf("ride_id" to it.rideId, "start" to RideStats.iso(it.start)) }
        val b0 = s.row.batteryStart
        val b1 = s.row.batteryEnd
        if (b0 != null && b1 != null) {
            // A charge during the pause is not battery saved.
            val used = b0 - b1 + s.chargedPct
            out["battery_used_pct"] = used.toLong()
            if (s.chargedPct > 0) out["battery_charged_pct"] = s.chargedPct.toLong()
            if (s.row.distanceKm >= 0.5) out["battery_pct_per_km"] = Py.round(used / s.row.distanceKm, 3)
        }
        return out
    }

    private fun summary(row: RideRow): LinkedHashMap<String, Any?> = RideStats.apiSummary(
        row.id, row.rideId, row.serial, row.start, row.end, row.durationS,
        RideSummary(
            distanceKm = row.distanceKm, ascentM = row.ascentM, descentM = row.descentM,
            batteryStart = row.batteryStart, batteryEnd = row.batteryEnd, odometerEndKm = row.odometerEndKm,
            maxSpeedKmh = row.maxSpeedKmh, avgRiderPowerW = row.avgRiderPowerW, avgMotorPowerW = row.avgMotorPowerW,
            maxHeartRate = row.maxHeartRate, avgHeartRate = row.avgHeartRate, riderEnergyKj = row.riderEnergyKj,
            movingTimeS = row.movingTimeS, avgSpeedKmh = row.avgSpeedKmh, avgCadence = row.avgCadence,
            maxRiderPowerW = row.maxRiderPowerW, maxMotorPowerW = row.maxMotorPowerW,
            assistSeconds = JSONObject(row.assistSeconds).let { o ->
                o.keys().asSequence().associateWith { o.getInt(it) }.toSortedMap()
            },
            sampleCount = row.sampleCount,
        ),
    )

    companion object {
        /** The files of [raw] as one: a single file as it is, several as a zip that Import reads. */
        internal fun oneFile(files: List<Pair<String, ByteArray>>): Pair<String, ByteArray> {
            files.singleOrNull()?.let { return it }
            val out = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(out).use { zip ->
                for ((name, bytes) in files) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            return oneFileName(files) to out.toByteArray()
        }

        internal fun oneFileName(files: List<Pair<String, ByteArray>>): String =
            files.singleOrNull()?.first ?: "${files[0].first.removeSuffix(".proto")}-merged.zip"

        private const val MAX_RIDE_LIST = 10_000

        /** Maps and lists to org.json, keeping nulls (as JSON null) and turning non-finite numbers into null. */
        fun json(v: Any?): Any = when (v) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject().also { o -> for ((k, x) in v) o.put(k.toString(), json(x)) }
            is List<*> -> JSONArray().also { a -> for (x in v) a.put(json(x)) }
            is Double -> if (v.isFinite()) v else JSONObject.NULL
            is Float -> if (v.isFinite()) v.toDouble() else JSONObject.NULL
            else -> v
        }
    }
}
