package io.github.pr0zak.avinoxsync.ride

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Several recordings of one outing read as one ride. The files themselves are never changed. */
object Merge {
    /**
     * [parts] as one ride, in time order. Distance and rider energy run on from part to part, and
     * the times stay as recorded, so the pause between two parts is a gap ([Ride.breaks]).
     */
    fun of(parts: List<Ride>): Ride {
        require(parts.isNotEmpty()) { "nothing to merge" }
        val rides = parts.sortedBy { it.start }
        if (rides.size == 1) return rides[0]
        val samples = ArrayList<Sample>(rides.sumOf { it.samples.size })
        var km = 0.0
        var kj = 0.0
        for (r in rides) {
            // The bike's energy counter can carry on from the ride before.
            val firstKj = r.samples.firstOrNull()?.riderEnergyKj ?: 0.0
            var lastKj = 0.0
            for (s in r.samples) {
                lastKj = maxOf(lastKj, s.riderEnergyKj - firstKj)
                samples.add(s.copy(distanceKm = km + s.distanceKm, riderEnergyKj = kj + maxOf(0.0, s.riderEnergyKj - firstKj)))
            }
            km += r.distanceKm
            kj += lastKj
        }
        return Ride(
            rideId = rides.first().rideId, start = rides.first().start, end = rides.last().end,
            ascentM = rides.sumOf { it.ascentM }, descentM = rides.sumOf { it.descentM },
            serial = rides.first().serial, samples = samples,
            breaks = rides.zipWithNext { a, b -> pause(a, b) }.filterNotNull(),
        )
    }

    /** From the end of [a] to the start of [b]. A ride's samples can run a little past its own start and end; null when no time is left between. */
    private fun pause(a: Ride, b: Ride): Pair<Long, Long>? {
        val go = minOf(b.start, b.samples.mapNotNull { it.timestamp }.minOrNull() ?: return null)
        val stop = maxOf(a.end, a.samples.mapNotNull { it.timestamp }.maxOrNull() ?: a.end)
        return (stop to go).takeIf { stop < go }
    }

    /** Battery drain of each part on its own: a charge during the pause would hide what came after it. */
    fun drain(parts: List<List<Sample>>): Drain.Result {
        val perKm = ArrayList<Double?>()
        val stretches = ArrayList<LinkedHashMap<String, Any?>>()
        var pct = 0L
        var km = 0.0
        val t0 = parts.firstOrNull { it.isNotEmpty() }?.first()?.timestamp ?: 0L
        for (p in parts) {
            if (p.isEmpty()) continue
            val d = Drain.of(p)
            val at = perKm.size.toLong()
            val later = p.first().timestamp!! - t0
            d.stretches.forEach { s ->
                stretches.add(LinkedHashMap(s).also {
                    it["i0"] = (s["i0"] as Long) + at; it["i1"] = (s["i1"] as Long) + at
                    it["t0"] = (s["t0"] as Long) + later; it["t1"] = (s["t1"] as Long) + later
                })
            }
            perKm.addAll(d.perKm)
            pct += d.measuredPct
            km += d.measuredKm.toDouble()
        }
        return Drain.Result(perKm, stretches, pct, if (km == 0.0) 0L else Py.round(km, 3))
    }

    /** Meters between two positions (latitude, longitude). */
    fun meters(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val rad = Math.PI / 180
        val h = sin((b.first - a.first) * rad / 2).pow(2) +
            cos(a.first * rad) * cos(b.first * rad) * sin((b.second - a.second) * rad / 2).pow(2)
        return 2 * 6_371_000.0 * asin(sqrt(min(1.0, h)))
    }
}
