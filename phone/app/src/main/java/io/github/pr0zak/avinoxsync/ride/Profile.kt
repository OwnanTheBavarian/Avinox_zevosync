package io.github.pr0zak.avinoxsync.ride

/**
 * The ride's climb profile by distance: [bins] equal steps from start to end with the average
 * elevation and the assist level used most in each. Without distances the steps are equal in samples.
 */
class Profile(alt: List<Float?>, assist: List<Int?>, dist: List<Float?>, bins: Int = 300) {
    /** Where each sample lies along the profile, 0..1, never decreasing. */
    private val pos: FloatArray
    val alt: List<Float?>
    val assist: List<Int?>

    init {
        val n = alt.size
        val last = (n - 1).coerceAtLeast(1)
        val start = dist.firstOrNull { it != null } ?: 0f
        val run = FloatArray(n)
        var far = 0f
        for (i in 0 until n) {
            dist.getOrNull(i)?.let { far = maxOf(far, it - start) }
            run[i] = far
        }
        pos = if (far > 0f) FloatArray(n) { run[it] / far } else FloatArray(n) { it.toFloat() / last }

        val alts = List(bins) { mutableListOf<Float>() }
        val levels = List(bins) { mutableListOf<Int>() }
        val visited = BooleanArray(bins)
        for (i in 0 until n) {
            val b = (pos[i] * bins).toInt().coerceIn(0, bins - 1)
            visited[b] = true
            alt[i]?.let { alts[b] += it }
            assist.getOrNull(i)?.let { levels[b] += it }
        }
        val a = alts.map { v -> if (v.isEmpty()) null else v.average().toFloat() }.toMutableList()
        val l = levels.map { v -> v.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key }.toMutableList()
        // A step no sample fell into (a short or fast ride) takes its value from its neighbors.
        // A step whose samples have no elevation stays empty, so a real gap still shows.
        var b = 0
        while (b < bins) {
            if (visited[b]) { b++; continue }
            val from = b - 1
            while (b < bins && !visited[b]) b++
            if (from < 0 || b >= bins) continue
            val y0 = a[from]; val y1 = a[b]
            for (k in from + 1 until b) {
                if (y0 != null && y1 != null) a[k] = y0 + (y1 - y0) * (k - from) / (b - from)
                l[k] = l[from]
            }
        }
        this.alt = a
        this.assist = l
    }

    /** Position of sample [i] along the profile, 0..1. */
    fun at(i: Int): Float = pos.getOrElse(i) { 0f }

    /** The sample nearest to [f] (0..1) along the profile; the first of them where the bike stood still. */
    fun sampleAt(f: Float): Int {
        if (pos.isEmpty()) return 0
        var lo = 0; var hi = pos.lastIndex
        while (lo < hi) { val m = (lo + hi) / 2; if (pos[m] < f) lo = m + 1 else hi = m }
        if (lo == 0 || pos[lo] - f <= f - pos[lo - 1]) return lo
        var k = lo - 1
        while (k > 0 && pos[k - 1] == pos[k]) k--
        return k
    }
}
