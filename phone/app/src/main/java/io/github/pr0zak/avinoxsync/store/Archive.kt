package io.github.pr0zak.avinoxsync.store

import android.content.Context
import io.github.pr0zak.avinoxsync.BuildConfig
import io.github.pr0zak.avinoxsync.Prefs
import io.github.pr0zak.avinoxsync.ride.Fit
import io.github.pr0zak.avinoxsync.ride.RideParser
import io.github.pr0zak.avinoxsync.ride.RideStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One file with every ride: the zip used by Export/Import (and, later, the
 * Drive backup).
 *
 *   meta.json              format, version, export time, which rides are merged,
 *                          non-secret settings (suspension setup, Max HR).
 *                          Never a key or token.
 *   raw/<serial>_<n>.proto each ride's file as the bike wrote it
 *   gpx/<date>_<n>.gpx     the track, for other apps (ignored on import)
 *   fit/<date>_<n>.fit     the ride as a FIT activity, for Garmin Connect and
 *                          other apps (ignored on import)
 *
 * A zip from Ride Explorer has its ride files outside any folder and no
 * meta.json; it is read too. A ride merged in Avinox Ride is a file of its own
 * there, next to the rides it was made from, and is left out when those are on
 * the phone, so the distance is not counted twice. So is a ride merged in Ride
 * Explorer, which has the number of its first ride; when a ride is missing it
 * is kept under a number of its own, so it never replaces that first ride.
 *
 * Import treats the zip as untrusted: only `meta.json`, `raw/<name>.proto` and
 * `<name>.proto` are read, by name and never written to disk under that name; each entry is
 * capped at 32 MB, the whole zip at 500 MB and 5,000 entries; every ride file
 * goes through the normal ingest (parsed before anything is stored, merged
 * by content and by bike serial and ride number). Nothing on the phone is
 * deleted. Settings in the file are returned to the caller, which applies
 * them only after the user confirms.
 */
object Archive {
    const val FORMAT = "avinox-rides"
    const val VERSION = 1
    private const val MAX_ENTRY = 32L * 1024 * 1024
    private const val MAX_TOTAL = 500L * 1024 * 1024
    private const val MAX_ENTRIES = 5_000
    private val RAW_NAME = Regex("""^(raw/)?[A-Za-z0-9_.\-]{1,100}\.proto$""")

    /** Ride Explorer's name for a merged ride: the numbers of its rides. */
    private val MERGED_NAME = Regex("""^Merged(-\d+){2,}\.proto$""")
    /** Numbers from here up are given to merged rides; a bike counts its rides from 1. */
    private const val OWN_NUMBERS = 0x8000_0000L

    data class ExportResult(val rides: Int, val gpx: Int, val fit: Int)

    data class Settings(val suspensionJson: String?, val hrMax: Int?) {
        val any get() = suspensionJson != null || hrMax != null
    }

    data class ImportResult(
        val stored: Int, val updated: Int, val same: Int, val skipped: Int,
        val settings: Settings?, val error: String? = null,
        /** Rides merged in Avinox Ride or Ride Explorer, left out because the rides they were made from are on the phone. */
        val merged: Int = 0,
    ) {
        val message: String get() = error?.let {
            val n = stored + updated
            if (n > 0) "$it $n ${if (n == 1) "ride was" else "rides were"} imported before that." else it
        } ?: buildString {
            append(if (stored == 1) "1 new ride" else "$stored new rides")
            if (updated > 0) append(", $updated updated")
            if (same > 0) append(", $same already on the phone")
            if (merged > 0) append(", $merged merged ${if (merged == 1) "ride" else "rides"} left out (separate rides are on the phone)")
            if (skipped > 0) append(", $skipped ${if (skipped == 1) "file" else "files"} not read")
        }
    }

    class BadArchive(message: String) : Exception(message)

    suspend fun export(context: Context, out: OutputStream, gpx: Boolean = true, store: LocalStore = LocalStore(context)): ExportResult = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val merges = Merges(store)
        val shown = merges.shown().sortedBy { it.row.start }
        val rows = shown.flatMap { it.parts }.sortedBy { it.start }
        var rides = 0
        var tracks = 0
        var fits = 0
        ZipOutputStream(out).use { zip ->
            val settings = JSONObject()
            prefs.suspensionJson.takeIf { it.isNotBlank() }?.let { runCatching { settings.put("suspension", JSONObject(it)) } }
            if (prefs.hrMax > 0) settings.put("hr_max", prefs.hrMax)
            val meta = JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("exported_at", RideStats.iso(System.currentTimeMillis() / 1000))
                .put("app_version", BuildConfig.VERSION_NAME)
                .put("rides", rows.size)
                .put("settings", settings)
                .put("merges", Merges.toJson(shown.filter { it.merged }.map { s -> Merges.Group(s.row.serial, s.parts.map { it.rideId }) }))
            zip.putNextEntry(ZipEntry("meta.json"))
            zip.write(meta.toString(2).toByteArray())
            zip.closeEntry()
            for (row in rows) {
                val f = store.rawFile(row.rawSha256)
                if (!f.exists()) continue
                val data = f.readBytes()
                val base = "${row.serial.filter { it.isLetterOrDigit() }}_${row.rideId}"
                zip.putNextEntry(ZipEntry("raw/$base.proto").apply { time = row.end * 1000 })
                zip.write(data)
                zip.closeEntry()
                rides++
            }
            // The tracks and activities are for other apps: a merged ride is one of each.
            if (gpx) {
                val names = HashSet<String>()
                for (s in shown) {
                    val row = s.row
                    val r = merges.read(s) ?: continue
                    val day = RideStats.iso(row.start).take(10)
                    // Two bikes can have the same ride number on the same day.
                    val plain = "${day}_${row.rideId}"
                    val name = generateSequence(1) { it + 1 }.map { if (it == 1) plain else "${plain}_$it" }.first { names.add(it) }
                    Gpx.of(r, "Ride ${row.rideId}")?.let { g ->
                        zip.putNextEntry(ZipEntry("gpx/$name.gpx").apply { time = row.end * 1000 })
                        zip.write(g.toByteArray())
                        zip.closeEntry()
                        tracks++
                    }
                    Fit.of(r)?.let { f ->
                        zip.putNextEntry(ZipEntry("fit/$name.fit").apply { time = row.end * 1000 })
                        zip.write(f)
                        zip.closeEntry()
                        fits++
                    }
                }
            }
        }
        ExportResult(rides, tracks, fits)
    }

    /** One import at a time: they share a folder for the merged rides. */
    private val importing = Mutex()

    suspend fun import(context: Context, input: InputStream, store: LocalStore = LocalStore(context)): ImportResult = importing.withLock { withContext(Dispatchers.IO) {
        var stored = 0
        var updated = 0
        var same = 0
        var skipped = 0
        var settings: Settings? = null
        var groups = emptyList<Merges.Group>()
        val new = HashSet<Pair<String?, Long?>>()
        var sawMeta = false
        var merged = 0
        val later = ArrayList<Pair<File, String>>()
        // Emptied first: an import that was cut short may have left files.
        val laterDir = File(context.cacheDir, "import-merged").apply { deleteRecursively(); mkdirs() }
        suspend fun add(bytes: ByteArray, name: String) {
            val r = store.ingest(bytes, name.removePrefix("raw/"))
            when (r.status) {
                "stored" -> { stored++; new.add(r.serial to r.rideId) }
                "updated" -> updated++
                else -> same++ // duplicate, or an older shorter copy
            }
        }
        var entries = 0
        var total = 0L
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw BadArchive("The file has more than $MAX_ENTRIES entries.")
                    val name = e.name
                    val wanted = !e.isDirectory && (name == "meta.json" || RAW_NAME.matches(name))
                    // Every entry is read through here, even one that is skipped: closing an
                    // entry unread would still inflate all of it, with no limit.
                    if (!wanted) { total += discard(zip, MAX_TOTAL - total); zip.closeEntry(); continue }
                    val bytes = readCapped(zip, MAX_ENTRY)
                    if (bytes == null) {
                        skipped++
                        total += MAX_ENTRY + discard(zip, MAX_TOTAL - total - MAX_ENTRY)
                        zip.closeEntry()
                        continue
                    }
                    zip.closeEntry()
                    total += bytes.size
                    if (total > MAX_TOTAL) throw BadArchive("The file holds more than 500 MB.")
                    if (name == "meta.json") {
                        sawMeta = true
                        settings = parseMeta(bytes)
                        groups = parseMerges(bytes)
                        continue
                    }
                    try {
                        if (RideParser.isMerged(bytes) || MERGED_NAME.matches(name) || RideParser.hasGaps(bytes)) {
                            // Only once the other rides are in is it known whether it is a merged
                            // ride and whether it is needed.
                            val f = File.createTempFile("merged", ".proto", laterDir)
                            later.add(f to name)
                            f.writeBytes(bytes)
                        } else add(bytes, name)
                    } catch (e: RideParser.FormatException) {
                        skipped++
                    }
                }
            }
            // Shortest first: a merged ride comes after the rides it was made from.
            for ((f, name) in later.sortedBy { it.first.length() }) try {
                val bytes = f.readBytes()
                f.delete()
                val number = RideParser.header(bytes).rideId
                // Merged in Ride Explorer: it has the number of its first ride.
                val borrowed = !RideParser.isMerged(bytes) && number < OWN_NUMBERS &&
                    (MERGED_NAME.matches(name) || store.holdsOtherRides(bytes))
                if (borrowed && store.putFirstRideBack(bytes)) updated++
                when {
                    store.hasPartsOf(bytes) -> merged++
                    borrowed -> {
                        val crc = java.util.zip.CRC32().apply { update(bytes) }.value
                        add(RideParser.withRideId(bytes, OWN_NUMBERS or crc), name)
                    }
                    else -> add(bytes, name)
                }
            } catch (e: RideParser.FormatException) {
                skipped++
            }
        } catch (e: BadArchive) {
            return@withContext ImportResult(stored, updated, same, skipped, null, e.message)
        } catch (e: java.util.zip.ZipException) {
            // Android 14+ refuses entry names with ".." or a leading "/" here (zip path traversal).
            val why = if (e.message?.contains("path", ignoreCase = true) == true) "The file has an entry with an unsafe name; nothing more was read."
                else if (stored + updated + same > 0) "The zip file is damaged."
                else "Not a readable zip file."
            return@withContext ImportResult(stored, updated, same, skipped, null, why)
        } catch (e: java.io.EOFException) {
            return@withContext ImportResult(stored, updated, same, skipped, null, "The zip file is incomplete.")
        } finally {
            laterDir.deleteRecursively()
        }
        if (!sawMeta && stored + updated + same + merged == 0) {
            return@withContext ImportResult(0, 0, 0, skipped, null, "Not an Avinox rides file.")
        }
        // Only for rides this file brought: one split on this phone since then stays split.
        Merges(store).restore(groups) { g -> g.rides.any { (g.serial to it) in new } }
        ImportResult(stored, updated, same, skipped, settings?.takeIf { it.any }, merged = merged)
    } }

    /** Applies settings read from a file (after the user confirmed). */
    fun applySettings(context: Context, s: Settings) {
        val prefs = Prefs(context)
        s.suspensionJson?.let { prefs.suspensionJson = it }
        s.hrMax?.let { prefs.hrMax = it }
    }

    private fun parseMerges(bytes: ByteArray): List<Merges.Group> {
        val o = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return emptyList()
        return if (o.optString("format") == FORMAT) Merges.fromJson(o.optJSONArray("merges")) else emptyList()
    }

    private fun parseMeta(bytes: ByteArray): Settings? {
        val o = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return null
        if (o.optString("format") != FORMAT) return null
        val s = o.optJSONObject("settings") ?: return null
        val susp = s.optJSONObject("suspension")?.takeIf { io.github.pr0zak.avinoxsync.isValidSuspension(it) }?.toString()
        val hr = if (s.has("hr_max")) s.optInt("hr_max", 0).takeIf { it in 100..250 } else null
        return Settings(susp, hr)
    }

    /** Reads and drops the rest of an entry; refuses the file when it runs past [budget] bytes. */
    private fun discard(input: InputStream, budget: Long): Long {
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) return n
            n += r
            if (n > budget) throw BadArchive("The file holds more than 500 MB.")
        }
    }

    /** The entry's bytes, or null when it is larger than [cap] (read no further than the cap). */
    private fun readCapped(input: InputStream, cap: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            n += r
            if (n > cap) return null
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }
}

/** A ride's track as GPX 1.1 (time, elevation, heart rate). Null when it has no positions. */
object Gpx {
    fun of(r: io.github.pr0zak.avinoxsync.ride.Ride, name: String): String? {
        val pts = RideStats.stored(r).filter { it.latitude != null && it.longitude != null }
        if (pts.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<gpx version="1.1" creator="ZevoSync" xmlns="http://www.topografix.com/GPX/1/1" """)
        sb.append("""xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">""").append('\n')
        sb.append("<trk><name>").append(name).append("</name><type>cycling</type><trkseg>\n")
        // A merged ride has one segment per part.
        val starts = ArrayDeque(r.breaks.map { it.second })
        for (s in pts) {
            var next = false
            while (starts.isNotEmpty() && s.timestamp!! >= starts.first()) { starts.removeFirst(); next = true }
            if (next && s !== pts.first()) sb.append("</trkseg><trkseg>\n")
            sb.append("""<trkpt lat="${"%.7f".format(java.util.Locale.ROOT, s.latitude)}" lon="${"%.7f".format(java.util.Locale.ROOT, s.longitude)}">""")
            s.altitudeM?.let { sb.append("<ele>").append("%.1f".format(java.util.Locale.ROOT, it)).append("</ele>") }
            s.timestamp?.let { sb.append("<time>").append(RideStats.iso(it).replace("+00:00", "Z")).append("</time>") }
            s.heartRate?.takeIf { it > 0 }?.let {
                sb.append("<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>").append(it)
                    .append("</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>")
            }
            sb.append("</trkpt>\n")
        }
        sb.append("</trkseg></trk></gpx>\n")
        return sb.toString()
    }
}
