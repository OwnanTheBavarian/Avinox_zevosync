package io.github.pr0zak.avinoxsync.store

import androidx.room.withTransaction
import io.github.pr0zak.avinoxsync.ride.Merge
import io.github.pr0zak.avinoxsync.ride.Ride
import io.github.pr0zak.avinoxsync.ride.RideParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** One ride as the lists show it: a ride of its own, or several merged into one. */
data class ShownRide(val row: RideRow, val parts: List<RideRow>) {
    val merged get() = parts.size > 1

    /** Battery charged between the parts, in %. A rise of 1 or 2 % is the gauge settling, not a charge. */
    val chargedPct: Int get() = parts.filter { it.batteryStart != null && it.batteryEnd != null }
        .zipWithNext { a, b -> b.batteryStart!! - a.batteryEnd!! }.filter { it > 2 }.sum()
}

/** Rides that follow each other closely enough to be one outing. */
data class MergeSuggestion(val rides: List<ShownRide>, val gapS: Long, val gapM: Double)

/**
 * Which rides are merged. Only their numbers are kept (one JSON value in `meta`): the rides and
 * their files stay as they are, so a split brings them back unchanged and a sync still knows them.
 */
class Merges(private val store: LocalStore) {
    private val dao = store.db.rides()

    data class Group(val serial: String, val rides: List<Long>)

    data class Saved(val groups: List<Group> = emptyList(), val skipped: Set<String> = emptySet())

    suspend fun saved(): Saved = parse(dao.meta(KEY))

    /** Every ride, newest first, with merged ones as one. */
    suspend fun shown(): List<ShownRide> = arrange(dao.rides(), saved().groups)

    /** The shown ride that [id] is, or is a part of. */
    suspend fun shown(id: Long): ShownRide? = shown().firstOrNull { s -> s.parts.any { it.id == id } }

    /** The ride before and after [id] on the same bike, when they can be merged with it. */
    suspend fun neighbors(id: Long): List<ShownRide> {
        val all = shown()
        val me = all.firstOrNull { s -> s.parts.any { it.id == id } } ?: return emptyList()
        val bike = all.filter { it.row.serial == me.row.serial }.sortedBy { it.row.start }
        val at = bike.indexOf(me)
        return listOfNotNull(
            bike.getOrNull(at - 1)?.takeIf { fits(it, me, NEIGHBOR_GAP_S) && it.parts.size + me.parts.size <= MAX_PARTS },
            bike.getOrNull(at + 1)?.takeIf { fits(me, it, NEIGHBOR_GAP_S) && it.parts.size + me.parts.size <= MAX_PARTS },
        )
    }

    /** Merges the rides with these ids (a merged ride brings all its parts). False when they do not follow each other on one bike. */
    suspend fun merge(ids: List<Long>): Boolean = store.db.withTransaction {
        val s = saved()
        val picked = arrange(dao.rides(), s.groups).filter { r -> r.parts.any { it.id in ids } }
        val parts = picked.flatMap { it.parts }.sortedBy { it.start }
        if (picked.size < 2 || parts.size > MAX_PARTS || !inOrder(parts)) return@withTransaction false
        val g = Group(parts[0].serial, parts.map { it.rideId })
        save(Saved(s.groups.filter { old -> old.serial != g.serial || old.rides.none { it in g.rides } } + g, s.skipped))
        true
    }

    /** Takes a merged ride apart; it is not suggested again. */
    suspend fun split(id: Long) = store.db.withTransaction {
        val s = saved()
        val me = arrange(dao.rides(), s.groups).firstOrNull { r -> r.merged && r.parts.any { it.id == id } } ?: return@withTransaction
        val numbers = me.parts.map { it.rideId }.toSet()
        save(Saved(s.groups.filterNot { it.serial == me.row.serial && it.rides.toSet() == numbers }, s.skipped + pairs(me.parts)))
    }

    /** Does not suggest these rides again. */
    suspend fun skip(m: MergeSuggestion) = store.db.withTransaction {
        val s = saved()
        save(s.copy(skipped = s.skipped + m.rides.zipWithNext { a, b -> pair(a.parts.last(), b.parts.first()) }))
    }

    /** Puts merges from a backup back, for rides that are all on the phone and not merged yet. Returns how many. */
    suspend fun restore(groups: List<Group>, new: (Group) -> Boolean): Int = store.db.withTransaction {
        var n = 0
        for (g in groups) {
            if (!new(g)) continue
            val s = saved()
            if (s.groups.any { old -> old.serial == g.serial && old.rides.any { it in g.rides } }) continue
            val parts = g.rides.distinct().mapNotNull { dao.ride(g.serial, it) }.sortedBy { it.start }
            if (parts.size != g.rides.size || !inOrder(parts)) continue
            save(s.copy(groups = s.groups + Group(g.serial, parts.map { it.rideId })))
            n++
        }
        n
    }

    /**
     * Rides that look like one outing, newest first: same bike, ride numbers in a row, at most
     * [MAX_GAP_S] apart, and the next one starts within [MAX_GAP_M] of where the last one ended.
     */
    suspend fun suggestions(): List<MergeSuggestion> = withContext(Dispatchers.IO) {
        val skipped = saved().skipped
        val out = ArrayList<MergeSuggestion>()
        for (bike in shown().groupBy { it.row.serial }.values) {
            var run = ArrayList<ShownRide>()
            var gapS = 0L
            var gapM = 0.0
            fun close() { if (run.size > 1) out.add(MergeSuggestion(run, gapS, gapM)); run = ArrayList(); gapS = 0; gapM = 0.0 }
            for (r in bike.sortedBy { it.row.start }) {
                val last = run.lastOrNull()
                if (last != null) {
                    val a = last.parts.last()
                    val b = r.parts.first()
                    val m = if (b.rideId == a.rideId + 1 && fits(last, r, MAX_GAP_S) && pair(a, b) !in skipped) metersBetween(a, b) else null
                    if (m == null || m > MAX_GAP_M || run.sumOf { it.parts.size } + r.parts.size > MAX_PARTS) close()
                    else { gapS = maxOf(gapS, b.start - a.end); gapM = maxOf(gapM, m) }
                }
                run.add(r)
            }
            close()
        }
        out.sortedByDescending { it.rides.last().row.start }
    }

    /** The ride's file, or all its files as one ride; null when one is missing or unreadable. */
    fun read(s: ShownRide): Ride? = parts(s)?.let { Merge.of(it) }

    fun parts(s: ShownRide): List<Ride>? = s.parts.map { row ->
        val f = store.rawFile(row.rawSha256)
        if (!f.exists()) return null
        runCatching { RideParser.parse(f.readBytes(), row.sourceFile) }.getOrNull() ?: return null
    }

    private fun metersBetween(a: RideRow, b: RideRow): Double? {
        val end = ends(a)?.second ?: return null
        val start = ends(b)?.first ?: return null
        return Merge.meters(end, start)
    }

    /** The ride's first and last position; null without any. */
    private fun ends(row: RideRow): Pair<Pair<Double, Double>, Pair<Double, Double>>? = ENDS.getOrPut(row.rawSha256) {
        val gps = runCatching { RideParser.parse(store.rawFile(row.rawSha256).readBytes()) }.getOrNull()?.samples
            ?.filter { it.latitude != null && it.longitude != null }.orEmpty()
        java.util.Optional.ofNullable(
            if (gps.isEmpty()) null
            else (gps.first().latitude!! to gps.first().longitude!!) to (gps.last().latitude!! to gps.last().longitude!!),
        )
    }.orElse(null)

    private suspend fun save(s: Saved) = dao.putMeta(MetaRow(KEY, JSONObject()
        .put("groups", toJson(s.groups)).put("skipped", JSONArray(s.skipped.toList())).toString()))

    companion object {
        const val KEY = "merges"
        const val MAX_GAP_S = 2 * 3600L
        const val MAX_GAP_M = 1000.0
        /** By hand, rides up to a day apart can be merged. */
        const val NEIGHBOR_GAP_S = 24 * 3600L
        private const val MAX_PARTS = 20
        private val ENDS = ConcurrentHashMap<String, java.util.Optional<Pair<Pair<Double, Double>, Pair<Double, Double>>>>()

        private fun pair(a: RideRow, b: RideRow) = "${a.serial}:${a.rideId}:${b.rideId}"
        private fun pairs(parts: List<RideRow>) = parts.zipWithNext { a, b -> pair(a, b) }

        private fun fits(a: ShownRide, b: ShownRide, maxGapS: Long) =
            a.row.serial == b.row.serial && b.row.start - a.row.end in 0..maxGapS

        private fun inOrder(parts: List<RideRow>) = parts.size > 1 &&
            parts.zipWithNext().all { (a, b) -> a.serial == b.serial && b.start >= a.end }

        internal fun arrange(rows: List<RideRow>, groups: List<Group>): List<ShownRide> {
            val by = rows.associateBy { it.serial to it.rideId }
            val used = HashSet<Long>()
            val out = ArrayList<ShownRide>()
            for (g in groups) {
                val parts = g.rides.mapNotNull { by[g.serial to it] }.sortedBy { it.start }
                if (parts.size < 2 || parts.size != g.rides.size || parts.any { it.id in used }) continue
                // A longer file received later can make them overlap: then they are separate again.
                if (!inOrder(parts)) continue
                used += parts.map { it.id }
                out.add(ShownRide(combine(parts), parts))
            }
            rows.filter { it.id !in used }.mapTo(out) { ShownRide(it, listOf(it)) }
            return out.sortedByDescending { it.row.start }
        }

        /** The summary of [parts] as one ride, under the first one's id. Averages are weighted by what they were taken over. */
        internal fun combine(parts: List<RideRow>): RideRow {
            fun avg(v: (RideRow) -> Double?, w: (RideRow) -> Int): Double? {
                val known = parts.filter { v(it) != null && w(it) > 0 }
                val total = known.sumOf { w(it) }
                return if (total == 0) null else known.sumOf { v(it)!! * w(it) } / total
            }
            fun counts(v: (RideRow) -> String): String {
                val sum = java.util.TreeMap<String, Int>()
                for (p in parts) JSONObject(v(p)).let { o -> o.keys().forEach { k -> sum.merge(k, o.getInt(k), Int::plus) } }
                return JSONObject(sum as Map<*, *>).toString()
            }
            fun total(json: String) = JSONObject(json).let { o -> o.keys().asSequence().sumOf { o.getInt(it) } }
            val moving = { r: RideRow -> r.movingTimeS }
            val last = parts.last()
            return parts.first().copy(
                end = last.end,
                durationS = last.end - parts.first().start,
                distanceKm = parts.sumOf { it.distanceKm },
                ascentM = parts.sumOf { it.ascentM },
                descentM = parts.sumOf { it.descentM },
                batteryStart = parts.firstNotNullOfOrNull { it.batteryStart },
                batteryEnd = parts.reversed().firstNotNullOfOrNull { it.batteryEnd },
                odometerEndKm = parts.reversed().firstNotNullOfOrNull { it.odometerEndKm },
                maxSpeedKmh = parts.mapNotNull { it.maxSpeedKmh }.maxOrNull(),
                avgRiderPowerW = avg({ it.avgRiderPowerW }, moving),
                avgMotorPowerW = avg({ it.avgMotorPowerW }, moving),
                maxHeartRate = parts.mapNotNull { it.maxHeartRate }.maxOrNull(),
                avgHeartRate = avg({ it.avgHeartRate }) { total(it.hrCounts) },
                riderEnergyKj = parts.mapNotNull { it.riderEnergyKj }.takeIf { it.isNotEmpty() }?.sum(),
                movingTimeS = parts.sumOf { it.movingTimeS },
                avgSpeedKmh = avg({ it.avgSpeedKmh }, moving),
                avgCadence = avg({ it.avgCadence }) { JSONObject(it.fieldCounts).optInt("cadence") },
                maxRiderPowerW = parts.mapNotNull { it.maxRiderPowerW }.maxOrNull(),
                maxMotorPowerW = parts.mapNotNull { it.maxMotorPowerW }.maxOrNull(),
                assistSeconds = counts { it.assistSeconds },
                sampleCount = parts.sumOf { it.sampleCount },
                storedCount = parts.sumOf { it.storedCount },
                hrCounts = counts { it.hrCounts },
                fieldCounts = counts { it.fieldCounts },
            )
        }

        fun toJson(groups: List<Group>) = JSONArray(groups.map { JSONObject().put("serial", it.serial).put("rides", JSONArray(it.rides)) })

        /** Groups from a backup or `meta`; anything not in the expected shape is left out. */
        fun fromJson(a: JSONArray?): List<Group> = (0 until minOf(a?.length() ?: 0, 5_000)).mapNotNull { i ->
            val o = a!!.optJSONObject(i) ?: return@mapNotNull null
            val r = o.optJSONArray("rides") ?: return@mapNotNull null
            val ids = (0 until minOf(r.length(), MAX_PARTS + 1)).map { r.optLong(it, -1) }
            Group(o.optString("serial"), ids).takeIf { ids.size in 2..MAX_PARTS && ids.all { it >= 0 } && ids.distinct().size == ids.size }
        }

        private fun parse(json: String?): Saved {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Saved()
            val sk = o.optJSONArray("skipped")
            return Saved(fromJson(o.optJSONArray("groups")), (0 until (sk?.length() ?: 0)).map { sk!!.optString(it) }.toSet())
        }
    }
}
