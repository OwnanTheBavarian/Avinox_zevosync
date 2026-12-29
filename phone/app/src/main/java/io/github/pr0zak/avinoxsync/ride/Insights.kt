package io.github.pr0zak.avinoxsync.ride

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What one ride shows next to the rider's earlier rides ("Ride insights"), and how the same
 * figures move over time ("Trends"). The texts are made here, so the app and the dashboard say
 * the same. They state figures only: no advice, no causes, nothing marked as good or bad.
 */
object Insights {
    /** Raise it when [measure] gives other numbers for the same file: kept figures are then worked out again. */
    const val VERSION = 1

    /** Rides under two miles are not compared. */
    const val MIN_KM = 2 * 1.609344

    /** Earlier rides needed before anything is called usual. */
    const val NEED = 10

    /** "Usual" comes from at most this many of the latest earlier rides. */
    private const val USUAL_RIDES = 50
    private const val DAY = 86_400L
    private const val CLIMB_PCT = 3.0
    val BEST_S = listOf(30, 300, 1200)
    private val BEST_NAME = listOf("30 seconds", "5 minutes", "20 minutes")

    /** One ride's figures worked out from its samples; null when the ride has too little of what a figure needs. */
    data class Figures(
        /** Highest average rider power over 30 s, 5 min and 20 min, in W. */
        val best: List<Double?> = listOf(null, null, null),
        /** Average heart rate while the rider pedals at 80-140 W. */
        val effortHr: Double? = null,
        /** The rider's part of rider and motor power on climbs, 0-1. */
        val riderShare: Double? = null,
        /** The part of the pedaling time on climbs below 60 rpm, 0-1. */
        val lowCadence: Double? = null,
        /** Rider power in the second half against the first, on the same gradients: -0.08 is 8 % less. */
        val secondHalf: Double? = null,
    )

    /** A ride among others: what its summary says and its [Figures]. */
    data class Entry(
        val id: Long, val serial: String, val start: Long, val km: Double, val ascentM: Double, val movingS: Int,
        /** Battery used in %, a charge in a pause not counted as saved. */
        val batteryUsed: Int?, val figures: Figures,
    ) {
        val compared get() = km >= MIN_KM
    }

    /** [Figures] with what the card needs on top of them: the numbers behind one and when it was. */
    class Measured(
        val figures: Figures, val halves: Pair<Double, Double>?, val modes: Modes?,
        val bestAt: List<LongRange?>, val climbs: List<LongRange>, val slowClimbs: List<LongRange>,
        val effort: List<LongRange>, val secondHalfAt: LongRange?,
    )

    /** Motor energy per km in two assist modes, on climbs of the same steepness. */
    data class Modes(val low: Int, val lowWhPerKm: Double, val high: Int, val highWhPerKm: Double)

    // ------------------------------------------------------------ one ride

    fun measure(r: Ride): Measured {
        val s = RideStats.stored(r)
        val moving = s.filter { it.speed >= 3 }
        val pedaling = moving.filter { it.cadence >= 20 && it.riderPower > 0 }
        val climbing = pedaling.filter { it.gradientPct >= CLIMB_PCT }
        val slow = climbing.filter { it.cadence < 60 }
        val enough = climbing.size >= 120
        val rider = climbing.sumOf { it.riderPower }
        val both = rider + climbing.sumOf { it.motorPower }
        val effort = pedaling.filter { it.riderPower in 80.0..140.0 && it.heartRate != null }
        val best = BEST_S.map { best(s, r.breaks, it) }
        val from = moving.getOrNull(moving.size / 2)?.timestamp
        val halves = from?.let { halves(pedaling, it) }
        return Measured(
            Figures(
                best = best.map { it?.first },
                effortHr = if (effort.size >= 120) effort.map { it.heartRate!! }.average() else null,
                riderShare = if (enough && both > 0) rider / both else null,
                lowCadence = if (enough) slow.size.toDouble() / climbing.size else null,
                secondHalf = halves?.let { it.second / it.first - 1 },
            ),
            halves, modes(s), best.map { it?.second }, spans(climbing), spans(slow), spans(effort),
            if (halves != null) from..s.last().timestamp!! else null,
        )
    }

    /**
     * The highest average rider power over [seconds] in a row, and when. Seconds without a sample
     * count as 0 W (up to 3 s are taken as the one before), and nothing runs across a [breaks] pause.
     */
    private fun best(s: List<Sample>, breaks: List<Pair<Long, Long>>, seconds: Int): Pair<Double, LongRange>? {
        var top: Pair<Double, LongRange>? = null
        val starts = breaks.map { it.second }
        var i = 0
        while (i < s.size) {
            var j = i + 1
            while (j < s.size && s[j].timestamp!! - s[j - 1].timestamp!! <= 1200 &&
                starts.none { s[j - 1].timestamp!! < it && it <= s[j].timestamp!! }
            ) j++
            val t0 = s[i].timestamp!!
            val w = DoubleArray((s[j - 1].timestamp!! - t0).toInt() + 1)
            for (k in i until j) {
                val at = (s[k].timestamp!! - t0).toInt()
                w[at] = s[k].riderPower
                val next = if (k + 1 < j) (s[k + 1].timestamp!! - t0).toInt() else at
                if (next - at <= 4) for (x in at + 1 until next) w[x] = s[k].riderPower
            }
            var sum = 0.0
            for (k in w.indices) {
                sum += w[k]
                if (k >= seconds) sum -= w[k - seconds]
                if (k >= seconds - 1 && sum > 0 && sum / seconds > (top?.first ?: 0.0)) top = sum / seconds to (t0 + k - seconds + 1)..(t0 + k)
            }
            i = j
        }
        return top
    }

    private val GRADES = doubleArrayOf(-3.0, -1.0, 1.0, 3.0, 5.0, 8.0, 12.0)
    private fun gradeBin(pct: Double) = GRADES.count { pct >= it }

    /**
     * Average pedaling power before and from [middle] on. Each gradient counts for as long as it was
     * ridden in the half that has less of it, so a climb at the end does not look like more power.
     */
    private fun halves(pedaling: List<Sample>, middle: Long): Pair<Double, Double>? {
        var w = 0
        var a = 0.0
        var b = 0.0
        for (same in pedaling.groupBy { gradeBin(it.gradientPct) }.values) {
            val (x, y) = same.partition { it.timestamp!! < middle }
            val n = minOf(x.size, y.size)
            if (n < 30) continue
            w += n
            a += n * x.map { it.riderPower }.average()
            b += n * y.map { it.riderPower }.average()
        }
        return if (w >= 300) a / w to b / w else null
    }

    /** The two assist modes with the most climbing on the same gradients; null without at least 500 m of it. */
    private fun modes(s: List<Sample>): Modes? {
        val by = HashMap<Pair<Int, Int>, DoubleArray>() // (mode, gradient) -> Wh, km
        for ((x, y) in s.zipWithNext()) {
            val dt = y.timestamp!! - x.timestamp!!
            val km = y.distanceKm - x.distanceKm
            if (dt !in 1..5 || km !in 0.0..0.1 || x.assist !in 1..5 || x.gradientPct < CLIMB_PCT || x.speed < 3) continue
            val sum = by.getOrPut(x.assist to gradeBin(x.gradientPct)) { DoubleArray(2) }
            sum[0] += x.motorPower * dt / 3600
            sum[1] += km
        }
        var most = 0.5
        var out: Modes? = null
        for (a in 1..5) for (b in a + 1..5) {
            var km = 0.0
            var wa = 0.0
            var wb = 0.0
            for (g in 0..GRADES.size) {
                val x = by[a to g] ?: continue
                val y = by[b to g] ?: continue
                val n = minOf(x[1], y[1])
                if (n < 0.05) continue
                km += n
                wa += n * x[0] / x[1]
                wb += n * y[0] / y[1]
            }
            if (km < most || wa <= 0 || wb <= 0) continue
            most = km
            out = if (wa <= wb) Modes(a, wa / km, b, wb / km) else Modes(b, wb / km, a, wa / km)
        }
        return out
    }

    /** The times of [s] as stretches; ones less than 10 s apart are one, ones under 5 s are left out. */
    private fun spans(s: List<Sample>): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (x in s) {
            val t = x.timestamp!!
            val last = out.lastOrNull()
            if (last != null && t - last.last <= 10) out[out.lastIndex] = last.first..t else out.add(t..t)
        }
        return out.filter { it.last - it.first >= 5 }
    }

    // ------------------------------------------------------------ usual

    /** The middle 60 % of [v]: from the 20th to the 80th percentile. */
    internal fun usual(v: List<Double>): ClosedFloatingPointRange<Double>? {
        if (v.size < NEED) return null
        val s = v.sorted()
        fun at(q: Double): Double {
            val x = q * (s.size - 1)
            val i = floor(x).toInt()
            return s[i] + (x - i) * (s[minOf(i + 1, s.lastIndex)] - s[i])
        }
        return at(0.2)..at(0.8)
    }

    /** What this rider's rides take from the battery by distance and climb. */
    internal class Battery(private val perKm: Double, private val perM: Double, rides: List<Entry>) {
        fun expected(km: Double, ascentM: Double) = perKm * km + perM * ascentM
        private val ratio = usual(rides.map { it.batteryUsed!! / expected(it.km, it.ascentM) })!!
        fun usual(km: Double, ascentM: Double) = expected(km, ascentM).let { it * ratio.start..it * ratio.endInclusive }
    }

    /** Fitted to [earlier] rides on the same bike, least squares with each ride weighted by 1/km; null with too few. */
    internal fun battery(earlier: List<Entry>): Battery? {
        val r = earlier.filter { it.compared && (it.batteryUsed ?: 0) > 0 }.takeLast(USUAL_RIDES)
        if (r.size < NEED) return null
        val xx = r.sumOf { it.km }
        val xy = r.sumOf { it.ascentM }
        val yy = r.sumOf { it.ascentM * it.ascentM / it.km }
        val xu = r.sumOf { it.batteryUsed!!.toDouble() }
        val yu = r.sumOf { it.ascentM * it.batteryUsed!! / it.km }
        val det = xx * yy - xy * xy
        if (det > 1e-6 * xx * yy) {
            val a = (xu * yy - yu * xy) / det
            val b = (yu * xx - xu * xy) / det
            if (a > 0 && b >= 0) return Battery(a, b, r)
        }
        // All rides alike in climb per km, or a climb that seems to save battery: distance only.
        return Battery(xu / xx, 0.0, r)
    }

    // ------------------------------------------------------------ the card

    private fun f(s: String, vararg a: Any) = String.format(Locale.US, s, *a)
    private fun signed(v: Int) = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0"

    fun modeName(level: Int) = when (level) { 1 -> "Eco"; 2 -> "Trail"; 3 -> "Turbo"; 4 -> "Auto"; 5 -> "Boost"; else -> "Off" }

    /**
     * The card's points, the most unusual first and at most three: battery always, the rest only when
     * outside the usual range (or a best in 90 days, or two assist modes at least 15 % apart).
     * [past] is every other ride; only earlier ones count. Distances are in km when [metric].
     */
    fun points(me: Entry, m: Measured, past: List<Entry>, metric: Boolean): List<Map<String, Any?>> {
        val before = past.filter { it.start < me.start && it.compared }.sortedBy { it.start }
        val bike = before.filter { it.serial == me.serial }
        val out = ArrayList<Pair<Double, Map<String, Any?>>>()
        batteryPoint(me, bike, metric)?.let(out::add)
        if (!me.compared) return out.map { it.second }

        fun range(v: Double?, scale: Int, of: (Figures) -> Double?): Triple<Int, IntRange, Double>? {
            val u = usual(bike.mapNotNull { of(it.figures) }.takeLast(USUAL_RIDES)) ?: return null
            val x = ((v ?: return null) * scale).roundToInt()
            val r = (u.start * scale).roundToInt()..(u.endInclusive * scale).roundToInt()
            return Triple(x, r, outside(x, r))
        }
        range(m.figures.lowCadence, 100) { it.lowCadence }?.takeIf { it.third > 0 }?.let { (v, r, score) ->
            out += score to point("cadence", "Low cadence on climbs: $v%", "Below 60 rpm, usually ${span(r)}%", "cadence", m.slowClimbs,
                "band" to band(v, r, "%", 0, 100, "gear"))
        }
        range(m.figures.riderShare, 100) { it.riderShare }?.takeIf { it.third > 0 }?.let { (v, r, score) ->
            out += score to point("share", "Rider did $v% of climbing work", "Usually ${span(r)}%", "power", m.climbs, "split" to v)
        }
        range(m.figures.effortHr, 1) { it.effortHr }?.takeIf { it.third > 0 }?.let { (v, r, score) ->
            out += score to point("heart", "Heart rate $v bpm, usually ${span(r)}", "At 80–140 W rider power", "hr", m.effort,
                "band" to band(v, r, " bpm", minOf(v, r.first) - 20, maxOf(v, r.last) + 20, "hr"))
        }
        range(m.figures.secondHalf, 100) { it.secondHalf }?.takeIf { it.third > 0 }?.let { (v, r, score) ->
            val (a, b) = m.halves ?: return@let
            val title = if (v == 0) "Rider power the same in both halves" else "Rider power ${if (v < 0) "down" else "up"} ${abs(v)}% in second half"
            val usually = if (r.first == r.last) "${signed(r.first)}%" else "${signed(r.first)}% to ${signed(r.last)}%"
            out += score to point("half", title, "On similar gradients, usually $usually", "power", listOfNotNull(m.secondHalfAt),
                "bars" to listOf(bar("First half", a, "W", "you"), bar("Second half", b, "W", "you")))
        }
        bestPoint(me, m, before)?.let(out::add)
        m.modes?.let { x ->
            val more = ((x.highWhPerKm / x.lowWhPerKm - 1) * 100).roundToInt()
            val per = if (metric) 1.0 else 1.609344
            val unit = if (metric) "Wh/km" else "Wh/mi"
            if (more >= 15) out += 0.5 to point("modes", "${modeName(x.high)} used $more% more than ${modeName(x.low)}",
                "Motor energy per ${if (metric) "km" else "mile"} on similar climbs", "assist", m.climbs,
                "bars" to listOf(bar(modeName(x.low), x.lowWhPerKm * per, unit, "assist${x.low}"), bar(modeName(x.high), x.highWhPerKm * per, unit, "assist${x.high}")))
        }
        val battery = out.firstOrNull { it.second["key"] == "battery" }
        val rest = out.filter { it !== battery }.sortedByDescending { it.first }.take(if (battery == null) 3 else 2)
        return (listOfNotNull(battery) + rest).sortedByDescending { it.first }.map { it.second }
    }

    private fun batteryPoint(me: Entry, bike: List<Entry>, metric: Boolean): Pair<Double, Map<String, Any?>>? {
        val used = me.batteryUsed?.takeIf { it > 0 } ?: return null
        val none = emptyList<LongRange>()
        if (!me.compared) return 0.0 to point("battery", "$used% battery used", "Too short to compare", "drain", none)
        val u = battery(bike)?.usual(me.km, me.ascentM)
        if (u == null) {
            val n = bike.count { (it.batteryUsed ?: 0) > 0 }
            // A few % used says too little about a whole battery.
            val range = if (used < 10) null else {
                val d = me.km / used * 100 / (if (metric) 1.0 else 1.609344)
                "Range at this rate: about ${if (d < 20) d.roundToInt() else (d / 5).roundToInt() * 5} ${if (metric) "km" else "miles"}"
            }
            return 0.0 to point("battery", "$used% battery used", range ?: "", "drain", none,
                "note" to "Comparing needs $NEED earlier rides, $n so far")
        }
        val r = u.start.roundToInt()..u.endInclusive.roundToInt()
        return outside(used, r) to point("battery", "$used% battery used, usually ${span(r)}%", "For this distance and climbing", "drain", none,
            "band" to band(used, r, "%", 0, minOf(100, ceil(maxOf(used, r.last) * 1.35).toInt()), "drain"))
    }

    /** The longest-standing kind of best this ride beat, against the rides of the 90 days before it. */
    private fun bestPoint(me: Entry, m: Measured, before: List<Entry>): Pair<Double, Map<String, Any?>>? {
        if (before.size < NEED) return null
        val recent = before.filter { it.start >= me.start - 90 * DAY }
        val i = BEST_S.indices.filter { i ->
            val old = recent.mapNotNull { it.figures.best[i] }
            old.size >= 3 && (m.figures.best[i]?.roundToInt() ?: 0) > old.max().roundToInt()
        }.maxByOrNull { i -> m.figures.best[i]!! / recent.mapNotNull { it.figures.best[i] }.max() } ?: return null
        val old = recent.mapNotNull { it.figures.best[i] }.max()
        val now = m.figures.best[i]!!
        return 1.5 + (now / old - 1) * 10 to point("best", "Best ${BEST_NAME[i]} in 90 days", "Average rider power", "power", listOfNotNull(m.bestAt[i]),
            "bars" to listOf(bar("This ride", now, "W", "you"), bar("Previous best", old, "W", "mute")))
    }

    /** How far [v] is outside [r], in halves of its width; 0 inside. */
    private fun outside(v: Int, r: IntRange): Double {
        val d = if (v < r.first) r.first - v else if (v > r.last) v - r.last else return 0.0
        return d / maxOf(1.0, (r.last - r.first) / 2.0)
    }

    private fun span(r: IntRange) = if (r.first == r.last) "${r.first}" else "${r.first}–${r.last}"

    private fun band(v: Int, usual: IntRange, unit: String, from: Int, to: Int, color: String) = linkedMapOf(
        "value" to v, "lo" to usual.first, "hi" to usual.last, "from" to from, "to" to to, "color" to color,
        "this" to "This ride $v$unit", "usual" to "Usual ${span(usual)}$unit",
    )

    private fun bar(label: String, v: Double, unit: String, color: String) =
        linkedMapOf("label" to label, "value" to v.roundToInt(), "unit" to unit, "color" to color)

    /** [chart] is the channel the point is about, [at] when in the ride it was. */
    private fun point(key: String, title: String, sub: String, chart: String, at: List<LongRange>, vararg more: Pair<String, Any?>) =
        linkedMapOf<String, Any?>("key" to key, "title" to title, "sub" to sub, "chart" to chart, "spans" to at.map { listOf(it.first, it.last) })
            .also { it.putAll(more) }

    // ------------------------------------------------------------ trends

    private class Kind(
        val key: String, val title: String, val sub: String, val unit: String, val color: String,
        /** The smallest change that is called one. */
        val step: Double, val name: String, val value: (Entry) -> Double?,
    )

    private val KINDS = BEST_S.indices.map { i ->
        Kind("best${BEST_S[i]}", "Best effort", "Highest average rider power", "W", "you", 5.0, "Best ${BEST_NAME[i]}") { it.figures.best[i] }
    } + listOf(
        Kind("heart", "Heart rate at the same effort", "At 80–140 W rider power", "bpm", "hr", 3.0, "Heart rate at the same effort") { it.figures.effortHr },
        Kind("share", "Rider share of climbing", "The motor did the rest", "%", "you", 3.0, "Rider share of climbing") { it.figures.riderShare?.times(100) },
        Kind("cadence", "Low cadence on climbs", "Climbing time below 60 rpm", "%", "gear", 4.0, "Low cadence on climbs") { it.figures.lowCadence?.times(100) },
        Kind("half", "Second-half power", "Compared with the first half, on similar gradients", "%", "you", 4.0, "Second-half power") { it.figures.secondHalf?.times(100) },
    )

    /**
     * Every trend over [range] ("90", "year" or "all"). A direction is only given with ten rides or
     * more, and when the first and last third differ by more than their spread explains.
     */
    fun trends(all: List<Entry>, range: String, now: Long, zone: ZoneId): Map<String, Any?> {
        val rides = all.sortedBy { it.start }
        val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
        val from = when (range) {
            "90" -> now - 90 * DAY
            "year" -> today.withDayOfYear(1).atStartOfDay(zone).toEpochSecond()
            else -> Long.MIN_VALUE
        }
        val compared = rides.filter { it.compared }
        val shown = compared.filter { it.start >= from }
        val against = againstUsual(compared)
        val battery = Kind("battery", "Battery use compared with usual", "For each ride’s distance and climbing", "%", "drain", 6.0, "Battery use") { against[it.id] }
        val changed = ArrayList<Map<String, Any?>>()
        val steady = ArrayList<String>()
        val series = (KINDS + battery).mapNotNull { k ->
            if (compared.none { k.value(it) != null }) return@mapNotNull null // never recorded, e.g. no heart-rate strap
            val pts = shown.mapNotNull { e -> k.value(e)?.let { e to it } }
            val signs = k.key == "half" || k.key == "battery"
            val text = { v: Double -> if (signs) signed(v.roundToInt()) else "${v.roundToInt()}" }
            val best = k.key.startsWith("best")
            val c = change(pts.map { it.second }, k.step)
            val unit = if (k.unit == "%") "%" else " ${k.unit}"
            if (c != null && (!best || k.key == "best300")) {
                val what = when { c.up == null -> null; c.up -> "Up"; else -> "Down" }
                if (what == null) steady += k.name else changed += linkedMapOf("name" to k.name,
                    "text" to "$what from ${text(c.first)}${if (k.unit == "%") "%" else ""} to ${text(c.last)}$unit")
            }
            val mean = pts.map { it.second }.takeIf { it.isNotEmpty() }?.average()
            val big = if (best) pts.maxOfOrNull { it.second } else c?.last ?: mean
            linkedMapOf(
                "key" to k.key, "title" to k.title, "sub" to k.sub, "unit" to k.unit, "color" to k.color, "signed" to signs,
                "value" to big?.let(text),
                "status" to when {
                    mean == null -> "No data"
                    best -> "Recent average ${text(c?.last ?: mean)}$unit"
                    c == null -> if (pts.size == 1) "1 ride" else "Average of ${pts.size} rides"
                    c.up == null -> "Steady"
                    else -> "${if (c.up) "Up" else "Down"} from ${text(c.first)}$unit"
                },
                "points" to pts.map { (e, v) -> linkedMapOf("id" to e.id, "t" to e.start, "v" to Py.round(v, 1)) },
                "line" to line(pts.map { it.second }).map { Py.round(it, 1) },
                "axis" to axis(pts.map { it.second }, signs),
            )
        }
        if (steady.isNotEmpty()) changed += linkedMapOf(
            "name" to steady.mapIndexed { i, s -> if (i == 0) s else s.replaceFirstChar { it.lowercase() } }.joinToString(", "), "text" to "Steady")
        return linkedMapOf(
            "range" to range, "rides" to shown.size, "need" to NEED, "from" to shown.firstOrNull()?.start, "to" to shown.lastOrNull()?.start,
            "summary" to changed, "series" to series, "weeks" to weeks(rides, range, today, zone),
        )
    }

    /** Battery used against the usual for each ride's distance and climb, in %, by ride; from the tenth ride of a bike on. */
    private fun againstUsual(compared: List<Entry>): Map<Long, Double> {
        val out = HashMap<Long, Double>()
        for (bike in compared.filter { (it.batteryUsed ?: 0) > 0 }.groupBy { it.serial }.values) {
            for (i in NEED until bike.size) {
                val e = bike[i]
                val b = battery(bike.subList(maxOf(0, i - USUAL_RIDES), i)) ?: continue
                out[e.id] = (e.batteryUsed!! / b.expected(e.km, e.ascentM) - 1) * 100
            }
        }
        return out
    }

    internal class Change(val first: Double, val last: Double, val up: Boolean?)

    /** The averages of the first and the last third of [v], and which way they differ; null under ten values. */
    internal fun change(v: List<Double>, step: Double): Change? {
        if (v.size < NEED) return null
        val n = v.size / 3
        val a = v.take(n)
        val b = v.takeLast(n)
        fun spread(x: List<Double>) = x.average().let { m -> x.sumOf { (it - m) * (it - m) } / (x.size - 1) / x.size }
        val d = b.average() - a.average()
        return Change(a.average(), b.average(), if (abs(d) >= step && abs(d) >= 2 * sqrt(spread(a) + spread(b))) d > 0 else null)
    }

    /** The average of each value and its neighbors: two to five on each side. Empty under five values. */
    private fun line(v: List<Double>): List<Double> {
        if (v.size < 5) return emptyList()
        val h = (v.size / 8).coerceIn(2, 5)
        return v.indices.map { i -> v.subList(maxOf(0, i - h), minOf(v.size, i + h + 1)).average() }
    }

    /** Whole, round ends and steps for [v], at most five lines; with 0 on it when [zero]. At least 20 wide, so small differences look small. */
    internal fun axis(v: List<Double>, zero: Boolean): Map<String, Any> {
        val a0 = minOf(v.minOrNull() ?: 0.0, if (zero) 0.0 else Double.MAX_VALUE)
        val b0 = maxOf(v.maxOrNull() ?: 1.0, if (zero) 0.0 else -Double.MAX_VALUE)
        val pad = maxOf(0.0, (20 - (b0 - a0)) / 2)
        val lo = if (a0 >= 0) maxOf(0.0, a0 - pad) else a0 - pad
        val hi = b0 + pad
        for (step in listOf(1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000)) {
            val a = floor(lo / step).toInt() * step
            var b = ceil(hi / step).toInt() * step
            if (b == a) b += step
            if ((b - a) / step <= 4) return linkedMapOf("lo" to a, "hi" to b, "step" to step)
        }
        return linkedMapOf("lo" to floor(lo).toInt(), "hi" to ceil(hi).toInt(), "step" to maxOf(1, (hi - lo).toInt()))
    }

    /** Moving hours per week, Monday first, every week from the first ride in the range to this one. Short rides count too. */
    private fun weeks(rides: List<Entry>, range: String, today: LocalDate, zone: ZoneId): Map<String, Any?>? {
        fun monday(d: LocalDate) = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val by = rides.groupBy { monday(Instant.ofEpochSecond(it.start).atZone(zone).toLocalDate()) }
        val last = monday(today)
        val begin = when (range) { "90" -> last.minusWeeks(12); "year" -> monday(today.withDayOfYear(1)); else -> LocalDate.MIN }
        val first = maxOf(by.keys.minOrNull() ?: return null, begin)
        val hours = (0..ChronoUnit.WEEKS.between(first, last)).map { w ->
            val d = first.plusWeeks(w)
            d to by[d].orEmpty().sumOf { it.movingS } / 3600.0
        }
        if (hours.isEmpty()) return null
        // This week is not over yet, so it does not count in the average.
        val full = hours.dropLast(1).ifEmpty { hours }
        return linkedMapOf(
            "average" to f("%.1f", full.map { it.second }.average()),
            "weeks" to hours.map { (d, h) -> linkedMapOf("start" to d.toString(), "hours" to Py.round(h, 2)) },
        )
    }
}
