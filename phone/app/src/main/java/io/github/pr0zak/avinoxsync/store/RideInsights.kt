package io.github.pr0zak.avinoxsync.store

import io.github.pr0zak.avinoxsync.ride.Insights
import io.github.pr0zak.avinoxsync.ride.RideParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.ZoneId

/**
 * Ride insights and Trends for the rides on this phone. The figures of a ride take a moment to
 * work out from its file, so they are kept in a file next to the rides. That file holds nothing
 * else: without it, or when it can't be read, they are worked out again.
 */
class RideInsights(private val store: LocalStore) {
    private val merges = Merges(store)
    private val file: File get() = store.insightsFile

    /** The card of ride [id] (or of the merged ride it is part of); null when missing or unreadable. */
    suspend fun card(id: Long, metric: Boolean): List<Map<String, Any?>>? = withContext(Dispatchers.IO) {
        val shown = merges.shown()
        val me = shown.firstOrNull { s -> s.parts.any { it.id == id } } ?: return@withContext null
        val m = Insights.measure(merges.read(me) ?: return@withContext null)
        val e = entry(me, m.figures)
        // A short ride is not compared, so the others need not be read for it.
        val past = if (e.compared) entries(shown.filter { it.row.start < me.row.start }) else emptyList()
        Insights.points(e, m, past, metric)
    }

    suspend fun trends(range: String, metric: Boolean, now: Long = System.currentTimeMillis() / 1000): Map<String, Any?> =
        withContext(Dispatchers.IO) { Insights.trends(entries(merges.shown()), range, now, ZoneId.systemDefault(), metric) }

    /** Works out what is missing, so the pages open at once later. */
    suspend fun fill() = withContext(Dispatchers.IO) { entries(merges.shown()); Unit }

    private fun key(s: ShownRide) = s.parts.joinToString("+") { it.rawSha256 }

    private suspend fun entries(rides: List<ShownRide>): List<Insights.Entry> = lock.withLock {
        val kept = load()
        var fresh = 0
        val out = ArrayList<Insights.Entry>()
        try {
            for (s in rides) {
                currentCoroutineContext().ensureActive()
                val k = key(s)
                val f = kept[k] ?: if (s.row.distanceKm < Insights.MIN_KM) Insights.Figures() else {
                    val r = merges.read(s) ?: continue
                    Insights.measure(r).figures.also { kept[k] = it; if (++fresh % 20 == 0) save(kept) }
                }
                out += entry(s, f)
            }
        } finally {
            if (fresh % 20 != 0) save(kept)
        }
        out
    }

    private fun entry(s: ShownRide, f: Insights.Figures): Insights.Entry {
        val b0 = s.row.batteryStart
        val b1 = s.row.batteryEnd
        return Insights.Entry(s.row.id, s.row.serial, s.row.start, s.row.distanceKm, s.row.ascentM, s.row.movingTimeS,
            if (b0 != null && b1 != null) b0 - b1 + s.chargedPct else null, f,
            s.row.avgRiderPowerW, s.row.avgMotorPowerW, s.row.avgHeartRate)
    }

    private fun load(): HashMap<String, Insights.Figures> {
        val out = HashMap<String, Insights.Figures>()
        runCatching {
            val o = JSONObject(file.readText())
            if (o.getString("version") != VERSION) return out
            val rides = o.getJSONObject("rides")
            for (k in rides.keys()) {
                val a = rides.getJSONArray(k)
                fun at(i: Int) = if (a.isNull(i)) null else a.getDouble(i)
                out[k] = Insights.Figures(listOf(at(0), at(1), at(2)), at(3), at(4), at(5))
            }
        }
        return out
    }

    private fun save(kept: Map<String, Insights.Figures>) {
        val rides = JSONObject()
        for ((k, f) in kept) rides.put(k, JSONArray((f.best + listOf(f.effortHr, f.riderShare, f.lowCadence)).map { it ?: JSONObject.NULL }))
        // Only speed is lost when this fails.
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.parentFile?.mkdirs()
            tmp.writeText(JSONObject().put("version", VERSION).put("rides", rides).toString())
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }

    companion object {
        private val VERSION = "${Insights.VERSION}.${RideParser.PARSER_VERSION}"
        private val lock = Mutex()
    }
}
