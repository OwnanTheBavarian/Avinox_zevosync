package io.github.pr0zak.avinoxsync.store

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.pr0zak.avinoxsync.ride.RideParser
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Runs on a phone: the ride store with Room and real files, on synthetic rides. */
@RunWith(AndroidJUnit4::class)
class LocalStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: RideDb
    private lateinit var store: LocalStore

    private lateinit var dir: java.io.File

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(context, RideDb::class.java).build()
        dir = java.io.File(context.cacheDir, "test-raw-${System.nanoTime()}")
        store = LocalStore(context, db, dir)
    }

    @After fun close() {
        db.close()
        dir.deleteRecursively()
    }




    @Test fun local_api_gives_the_dashboard_shapes() = runTest {
        store.ingest(ride(701, start = 1_760_000_000), "a.proto")
        store.ingest(ride(702, start = 1_760_100_000), "b.proto")
        val api = LocalApi(context, store)
        val list = api.rides()
        assertEquals(listOf(702L, 701L), list.map { it.getLong("ride_id") }) // newest first
        val id = list[0].getLong("id")
        val d = api.ride(id)!!
        for (k in listOf("track", "series", "drain", "distance_km", "battery_pct_per_km")) assertTrue(k, d.has(k))
        val series = d.getJSONObject("series")
        assertEquals(series.getJSONArray("t").length(), series.getJSONArray("battery_drain_pct_per_km").length())
        assertTrue(d.isNull("max_heart_rate") || d.get("max_heart_rate") is Number)
        assertEquals(null, api.ride(999_999))
        val latest = api.latest(io.github.pr0zak.avinoxsync.Prefs(context))!!
        assertEquals(702L, latest.getJSONObject("last_ride").getLong("ride_id"))
    }

    private fun otherStore(): Pair<LocalStore, RideDb> {
        val db2 = Room.inMemoryDatabaseBuilder(context, RideDb::class.java).build()
        return LocalStore(context, db2, java.io.File(context.cacheDir, "test-raw2-${System.nanoTime()}")) to db2
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bos).use { z ->
            for ((n, b) in entries) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b); z.closeEntry() }
        }
        return bos.toByteArray()
    }

    @Test fun a_shared_ride_is_the_file_the_bike_wrote() = runTest {
        val bytes = ride(510)
        store.ingest(bytes, "bike:510")
        val id = db.rides().ride("TESTSERIAL0001", 510)!!.id
        val (name, data) = LocalApi(context, store).raw(id)!!.single()
        assertEquals("zevosync-2025-10-09-510.proto", name) // no serial in the name
        org.junit.Assert.assertArrayEquals(bytes, data)
        assertNull(LocalApi(context, store).raw(id + 1))
    }

    private suspend fun ids(vararg n: Long) = n.map { db.rides().ride("TESTSERIAL0001", it)!!.id }

    @Test fun merge_then_split() = runTest {
        val t = 1_760_000_000L
        val files = listOf(ride(601, start = t, gps = true), ride(602, start = t + 1_500, gps = true), ride(603, start = t + 80_000, gps = true))
        files.forEach { store.ingest(it, "x") }
        val merges = Merges(store)
        val api = LocalApi(context, store)
        val before = api.rides().map { it.toString() }
        // 601 and 602 are in a row and 15 min apart; 603 is a day later. All start at the same place.
        val s = merges.suggestions()
        assertEquals(listOf(listOf(601L, 602L)), s.map { m -> m.rides.map { it.row.rideId } })
        assertEquals(900L, s[0].gapS)

        assertTrue(merges.merge(s[0].rides.map { it.row.id }))
        assertEquals(emptyList<Any>(), merges.suggestions())
        val list = api.rides()
        assertEquals(listOf(603L, 601L), list.map { it.getLong("ride_id") })
        val (first, second) = ids(601, 602)
        val d = api.ride(second)!! // a part's id opens the merged ride
        assertEquals(first, d.getLong("id"))
        // The list's quick summary is the same as one made from every sample.
        val full = io.github.pr0zak.avinoxsync.ride.RideStats.summarize(merges.read(merges.shown(first)!!)!!)
        val row = merges.shown(first)!!.row
        assertEquals(full.distanceKm, row.distanceKm, 1e-9)
        assertEquals(full.avgRiderPowerW!!, row.avgRiderPowerW!!, 1e-6)
        assertEquals(full.avgHeartRate!!, row.avgHeartRate!!, 1e-6)
        assertEquals(full.avgSpeedKmh!!, row.avgSpeedKmh!!, 1e-6)
        assertEquals(full.movingTimeS, row.movingTimeS)
        assertEquals(full.sampleCount, row.sampleCount)
        val series = d.getJSONObject("series")
        assertEquals(1_200, series.getJSONArray("t").length())
        assertEquals(1_200, series.getJSONArray("battery_drain_pct_per_km").length())
        assertEquals(2, api.raw(first)!!.size)
        // Saved as one zip, which an empty phone can import.
        val (name, zipped) = LocalApi.oneFile(api.raw(first)!!)
        assertTrue(name.endsWith("-merged.zip"))
        otherStore().let { (s, d) -> assertEquals(2, Archive.import(context, java.io.ByteArrayInputStream(zipped), s).stored); d.close() }
        assertTrue(api.fit(first) != null)
        assertEquals(setOf(601L, 602L, 603L), store.rideIds()) // a sync still knows every ride

        // The totals count the merged ride once, and their list adds up to them.
        val totals = api.totals()!!
        val listed = totals.getJSONArray("ride_list")
        assertEquals(merges.shown().size, totals.getInt("rides"))
        assertEquals(totals.getInt("rides"), listed.length())
        assertEquals(totals.getDouble("distance_km"), (0 until listed.length()).sumOf { listed.getJSONObject(it).getDouble("distance_km") }, 0.05)

        merges.split(second)
        assertEquals(before, api.rides().map { it.toString() })
        assertEquals(emptyList<Any>(), merges.suggestions()) // not suggested again
        // By hand it can still be merged, and with the ride a day later too.
        assertEquals(listOf(601L, 603L), merges.neighbors(second).map { it.row.rideId })
        assertTrue(merges.merge(listOf(first, second)))
        assertTrue(merges.merge(listOf(first, ids(603)[0])))
        assertEquals(3, merges.shown(first)!!.parts.size)
        assertEquals(1, merges.saved().groups.size)
    }

    @Test fun rides_kept_separate_are_not_suggested_again() = runTest {
        store.ingest(ride(611, start = 1_760_000_000, gps = true), "x"); store.ingest(ride(612, start = 1_760_001_500, gps = true), "x")
        val merges = Merges(store)
        merges.skip(merges.suggestions().single())
        assertEquals(emptyList<Any>(), merges.suggestions())
        assertEquals(2, merges.shown().size)
        assertFalse(merges.merge(ids(611))) // one ride is not a merge
    }

    @Test fun a_merged_ride_with_a_missing_file_can_be_split() = runTest {
        store.ingest(ride(631, start = 1_760_000_000), "x"); store.ingest(ride(632, start = 1_760_001_500), "x")
        val merges = Merges(store)
        val (first, second) = ids(631, 632)
        assertTrue(merges.merge(listOf(first, second)))
        assertTrue(store.rawFile(db.rides().ride(second)!!.rawSha256).delete())
        val api = LocalApi(context, store)
        assertNull(api.ride(first))
        assertEquals(2, merges.shown(first)!!.parts.size) // what the ride page needs to offer Split
        merges.split(first)
        assertNotNull(api.ride(first))
    }

    @Test fun two_bikes_with_the_same_ride_number_are_both_exported() = runTest {
        store.ingest(ride(641, gps = true), "x"); store.ingest(ride(641, gps = true, serial = "TESTSERIAL0002"), "x")
        val ex = Archive.export(context, ByteArrayOutputStream(), store = store)
        assertEquals(Triple(2, 2, 2), Triple(ex.rides, ex.gpx, ex.fit))
    }

    @Test fun a_backup_brings_merges_back_once() = runTest {
        store.ingest(ride(621, start = 1_760_000_000, gps = true), "x"); store.ingest(ride(622, start = 1_760_001_500, gps = true), "x")
        Merges(store).merge(ids(621, 622))
        val bos = ByteArrayOutputStream()
        val ex = Archive.export(context, bos, store = store)
        assertEquals(Triple(2, 1, 1), Triple(ex.rides, ex.gpx, ex.fit)) // both files, one track and one activity
        val (other, db2) = otherStore()
        try {
            suspend fun load() = Archive.import(context, java.io.ByteArrayInputStream(bos.toByteArray()), other)
            assertEquals(2, load().stored)
            val m = Merges(other)
            assertEquals(2, m.shown().single().parts.size)
            m.split(m.shown().single().row.id)
            load()
            assertEquals(2, m.shown().size) // split on this phone: stays split
        } finally {
            db2.close()
        }
    }

    @Test fun export_then_import_into_an_empty_phone() = runTest {
        store.ingest(ride(801), "a.proto"); store.ingest(ride(802), "b.proto")
        val bos = java.io.ByteArrayOutputStream()
        val ex = Archive.export(context, bos, gpx = true, store = store)
        assertEquals(2, ex.rides)
        val (other, db2) = otherStore()
        try {
            val r = Archive.import(context, java.io.ByteArrayInputStream(bos.toByteArray()), other)
            assertEquals(null, r.error)
            assertEquals(2, r.stored)
            assertEquals(setOf(801L, 802L), other.rideIds())
            // Again: nothing new, nothing removed.
            val again = Archive.import(context, java.io.ByteArrayInputStream(bos.toByteArray()), other)
            assertEquals(0, again.stored); assertEquals(2, again.same)
            assertEquals(2, other.count())
        } finally { db2.close() }
    }

    @Test fun import_reads_only_rides_and_meta() = runTest {
        val good = ride(811)
        // Names that climb out of the folder: the whole file is refused.
        for (evil in listOf("../evil.proto", "raw/../../evil.proto", "/abs/raw/x.proto")) {
            val r = Archive.import(context, java.io.ByteArrayInputStream(zip(evil to ride(812), "raw/good.proto" to good)), store)
            assertTrue(evil, r.error != null || store.rideIds() == setOf(811L))
            assertFalse(evil, 812L in store.rideIds())
        }
        val data = zip(
            "raw/sub/dir.proto" to ride(815),
            "other/x.proto" to ride(816),
            "raw/notaride.proto" to ByteArray(500) { 7 },
            "raw/good.proto" to good,
            "meta.json" to """{"format":"avinox-rides","settings":{"hr_max":185,"suspension":{"fork":{},"shock":{}}}}""".toByteArray(),
        )
        val r = Archive.import(context, java.io.ByteArrayInputStream(data), store)
        assertEquals(setOf(811L), store.rideIds())
        assertEquals(1, r.skipped) // the file that is not a ride
        assertEquals(185, r.settings?.hrMax)
        assertTrue(r.settings?.suspensionJson != null)
    }

    @Test fun imports_a_ride_explorer_zip_without_counting_merged_rides_twice() = runTest {
        val t = 1_760_000_000L
        val one = ride(841, start = t); val two = ride(842, start = t + 900)
        // Avinox Ride's merged file: both rides' samples under a number of its own.
        val both = ride(3_000_000_001, n = 1_500, extra = -300, start = t, merged = true)
        val r = Archive.import(context, java.io.ByteArrayInputStream(
            zip("ride_rec_-1766000000000.proto" to both, "ride_rec_841.proto" to one, "ride_rec_842.proto" to two)), store)
        assertEquals(null, r.error)
        assertEquals(2, r.stored); assertEquals(1, r.merged)
        assertEquals(setOf(841L, 842L), store.rideIds())
    }

    @Test fun a_merged_ride_is_kept_when_its_rides_are_missing() = runTest {
        val t = 1_760_000_000L
        val both = ride(3_000_000_001, n = 1_500, extra = -300, start = t, merged = true)
        val r = Archive.import(context, java.io.ByteArrayInputStream(zip("m.proto" to both, "ride_rec_841.proto" to ride(841, start = t))), store)
        assertEquals(2, r.stored); assertEquals(0, r.merged)
        assertFalse(java.io.File(context.cacheDir, "import-merged").exists())
        // The same file again is the ride that is already there.
        val again = Archive.import(context, java.io.ByteArrayInputStream(zip("m.proto" to both)), store)
        assertEquals(1, again.same); assertEquals(0, again.merged)
    }

    @Test fun a_merged_ride_is_not_a_part_of_another() = runTest {
        // Rides B and C are missing: A and the merged A+B must not pass for all of A+B+C.
        val t = 1_760_000_000L
        val ab = ride(3_000_000_001, n = 1_200, start = t, merged = true)
        val abc = ride(3_000_000_002, n = 1_800, start = t, merged = true)
        val r = Archive.import(context, java.io.ByteArrayInputStream(zip("a.proto" to ride(851, start = t), "ab.proto" to ab, "abc.proto" to abc)), store)
        assertEquals(3, r.stored); assertEquals(0, r.merged)
    }

    @Test fun a_zip_with_only_a_merged_ride_that_is_here_already() = runTest {
        val t = 1_760_000_000L
        store.ingest(ride(861, start = t), "a"); store.ingest(ride(862, start = t + 600), "b")
        val r = Archive.import(context, java.io.ByteArrayInputStream(zip("m.proto" to ride(3_000_000_003, n = 1_200, start = t, merged = true))), store)
        assertEquals(null, r.error); assertEquals(1, r.merged); assertEquals(0, r.stored)
    }

    /** A ride merged in Ride Explorer: the first ride's number, and nothing that marks it as merged. */
    private fun explorerZip(vararg singles: Pair<Long, Long>): Pair<ByteArray, Array<Pair<String, ByteArray>>> {
        val start = singles.first().second
        val n = (singles.last().second + 600 - start).toInt()
        return ride(singles.first().first, n = n, extra = singles.size * 600 - n, start = start) to
            singles.map { (id, at) -> "BIKE_$id.proto" to ride(id, start = at) }.toTypedArray()
    }

    private suspend fun import(vararg files: Pair<String, ByteArray>) =
        Archive.import(context, java.io.ByteArrayInputStream(zip(*files)), store)

    @Test fun a_ride_merged_in_ride_explorer_does_not_replace_its_first_ride() = runTest {
        val t = 1_760_000_000L
        val (all, one) = explorerZip(871L to t, 872L to t + 1_600, 873L to t + 5_000)
        // With its own name and without, before and after the rides it was made from.
        for (name in listOf("Merged-871-872-873.proto", "renamed.proto")) for (first in listOf(true, false)) {
            val r = if (first) import(name to all, *one) else import(*one, name to all)
            assertEquals(null, r.error); assertEquals(1, r.merged); assertEquals(0, r.updated)
            assertEquals(setOf(871L, 872L, 873L), store.rideIds())
            assertEquals(listOf(600, 600, 600), db.rides().rides().map { it.sampleCount })
        }
    }

    @Test fun a_ride_merged_in_ride_explorer_gets_its_own_number_when_a_ride_is_missing() = runTest {
        val t = 1_760_000_000L
        val (all, one) = explorerZip(881L to t, 882L to t + 1_600)
        val r = import(one[0], "Merged-881-882.proto" to all)
        assertEquals(2, r.stored); assertEquals(0, r.updated); assertEquals(0, r.merged)
        assertEquals(600, db.rides().ride("TESTSERIAL0001", 881)!!.sampleCount)
        assertEquals(1, store.rideIds().count { it >= 0x8000_0000L })
        val again = import("Merged-881-882.proto" to all)
        assertEquals(1, again.same); assertEquals(0, again.stored)
        // Exported and imported again it keeps that number.
        val own = store.rideIds().max()
        val back = import("raw/x_$own.proto" to store.rawFile(db.rides().ride("TESTSERIAL0001", own)!!.rawSha256).readBytes())
        assertEquals(1, back.same); assertEquals(2, store.count())
    }

    @Test fun importing_again_repairs_a_first_ride_that_was_replaced() = runTest {
        val t = 1_760_000_000L
        for (singleFirst in listOf(true, false)) {
            val id = if (singleFirst) 891L else 895L
            val at = if (singleFirst) t else t + 100_000
            val (all, one) = explorerZip(id to at, id + 1 to at + 1_600)
            // As 0.27.0 did: every file stored as it came.
            if (singleFirst) store.ingest(one[0].second, "a")
            store.ingest(all, "m")
            store.ingest(one[1].second, "b")
            assertEquals(1_200, db.rides().ride("TESTSERIAL0001", id)!!.sampleCount)
            val r = import("Merged-$id-${id + 1}.proto" to all, *one)
            assertEquals(1, r.updated); assertEquals(1, r.merged); assertEquals(0, r.stored)
            assertEquals(600, db.rides().ride("TESTSERIAL0001", id)!!.sampleCount)
        }
        assertEquals(4, store.count())
    }

    @Test fun a_longer_file_of_a_ride_with_a_pause_still_replaces_the_short_one() = runTest {
        store.ingest(ride(899, n = 300), "early")
        val r = import("BIKE_899.proto" to ride(899, n = 1_500, extra = -400))
        assertEquals(1, r.updated); assertEquals(0, r.merged)
        assertEquals(1_100, db.rides().ride("TESTSERIAL0001", 899)!!.sampleCount)
    }

    @Test fun an_incomplete_zip_says_what_it_brought() = runTest {
        val whole = zip("raw/a.proto" to ride(1), "raw/b.proto" to ride(2, start = 1_760_100_000))
        val r = Archive.import(context, java.io.ByteArrayInputStream(whole.copyOf(whole.size * 3 / 4)), store)
        assertEquals("The zip file is incomplete. 1 ride was imported before that.", r.message)
        assertEquals(1, r.stored)
    }

    @Test fun import_refuses_junk() = runTest {
        val notZip = Archive.import(context, java.io.ByteArrayInputStream(ByteArray(100) { 1 }), store)
        assertTrue(notZip.error != null)
        val empty = Archive.import(context, java.io.ByteArrayInputStream(zip("readme.txt" to "hi".toByteArray())), store)
        assertEquals("Not an Avinox rides file.", empty.error)
        val badSettings = Archive.import(context, java.io.ByteArrayInputStream(
            zip("meta.json" to """{"format":"avinox-rides","settings":{"hr_max":9999}}""".toByteArray(), "raw/a.proto" to ride(821))), store)
        assertEquals(null, badSettings.settings) // an out-of-range Max HR is ignored
        assertEquals(0, store.count() - 1)
    }

    @Test fun an_oversized_entry_is_skipped_without_reading_it_all() = runTest {
        val big = ByteArray(33 * 1024 * 1024) // 33 MB of zeros: tiny compressed
        val r = Archive.import(context, java.io.ByteArrayInputStream(zip("raw/big.proto" to big, "raw/ok.proto" to ride(831))), store)
        assertEquals(1, r.skipped)
        assertEquals(1, r.stored)
    }

    // --- a tiny ride-file writer -------------------------------------------
    private fun varint(out: ByteArrayOutputStream, v: Long) {
        var x = v
        while (true) {
            if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }
            out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7
        }
    }

    private fun field(out: ByteArrayOutputStream, n: Int, v: Long) { varint(out, n.toLong() shl 3); varint(out, v) }

    /** A ride of [n] seconds at 18 km/h, battery stepping down, HR 120-139. */
    private fun ride(rideId: Long, n: Int = 600, start: Long = 1_760_000_000, extra: Int = 0, gps: Boolean = false, serial: String = "TESTSERIAL0001", merged: Boolean = false): ByteArray {
        val h = ByteArray(RideParser.HEADER_SIZE)
        fun le32(p: Int, v: Long) { for (i in 0 until 4) h[p + i] = ((v ushr (8 * i)) and 0xFF).toByte() }
        le32(0, 0xA5A5A5A5L); h[4] = 8; le32(6, rideId); le32(10, start); le32(14, start + n)
        le32(22, 40.5f.toRawBits().toLong()); le32(26, 38.0f.toRawBits().toLong())
        serial.toByteArray().copyInto(h, 110)
        val out = ByteArrayOutputStream()
        out.write(h)
        for (i in 0 until n + extra) {
            val p = ByteArrayOutputStream()
            if (merged) field(p, 5, 8)
            field(p, 7, 1800); field(p, 8, 2); field(p, 13, 15000)
            field(p, 23, (i * 5).toLong()); field(p, 51, (120 + i % 20).toLong())
            if (gps) for ((n, v) in listOf(31 to 38.9, 32 to -94.6)) { // standing still, as 64-bit floats
                varint(p, (n.toLong() shl 3) or 1); for (k in 0 until 8) p.write((v.toRawBits() ushr (8 * k)).toInt() and 0xFF)
            }
            field(p, 71, (90 - i / 100).toLong()); field(p, 72, start + i)
            val b = p.toByteArray()
            out.write(0xEB); out.write(0x02); out.write(b.size and 0xFF); out.write(b.size shr 8)
            out.write(b); out.write(0); out.write(0)
        }
        return out.toByteArray()
    }
    // -----------------------------------------------------------------------

    @Test fun insights_compare_with_earlier_rides_and_are_kept() = runTest {
        for (i in 0 until 12) store.ingest(ride(900L + i, n = 900, start = 1_760_000_000L + i * 86_400), "a.proto")
        val api = LocalApi(context, store)
        val ids = api.rides().map { it.getLong("id") } // newest first
        val p = api.insights(ids[0], metric = false)!!.getJSONArray("points").getJSONObject(0)
        assertEquals("8% battery used, usually 8%", p.getString("title"))
        assertEquals("Needs 10 earlier rides to compare, 2 so far", api.insights(ids[9], metric = false)!!.getJSONArray("points").getJSONObject(0).getString("note"))
        assertNull(api.insights(999_999, metric = false))

        val all = api.trends("all", metric = false)
        assertEquals(12, all.getInt("rides"))
        val both = all.getJSONArray("charts").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.first { it.getString("key") == "both" }.getJSONArray("options").getJSONObject(0)
        assertEquals(12, both.getJSONArray("rides").length())

        // The figures are kept, so the rides' files are not read again; a damaged file is made again.
        assertTrue(store.insightsFile.exists())
        val raw = store.rawFile(db.rides().ride(ids[11])!!.rawSha256)
        val bytes = raw.readBytes()
        raw.delete()
        assertEquals(all.toString(), api.trends("all", metric = false).toString())
        raw.writeBytes(bytes)
        store.insightsFile.writeText("{")
        assertEquals(all.toString(), api.trends("all", metric = false).toString())

        // Two rides merged count as one.
        assertTrue(Merges(store).merge(ids.take(2)))
        assertEquals(11, api.trends("all", metric = false).getInt("rides"))
        store.insightsFile.delete()
    }

    @Test fun stores_once_and_deduplicates() = runTest {
        val data = ride(501)
        assertEquals("stored", store.ingest(data, "a.proto").status)
        assertEquals("duplicate", store.ingest(data, "a.proto").status)
        assertEquals(1, store.count())
        assertEquals(setOf(501L), store.rideIds())
        val sha = LocalStore.sha256(data)
        assertTrue(store.rawFile(sha).exists())
        assertEquals(data.size.toLong(), store.rawFile(sha).length())

        val row = db.rides().ride("TESTSERIAL0001", 501)!!
        assertEquals(600L, row.durationS)
        assertEquals(2.995, row.distanceKm, 1e-9)
        assertEquals(90, row.batteryStart)
        assertEquals(85, row.batteryEnd)
        assertEquals(600, row.movingTimeS)
        assertEquals(600, row.storedCount)
        assertEquals(30, JSONObject(row.hrCounts).getInt("120"))
        assertEquals(600, JSONObject(row.fieldCounts).getInt("speed_kmh"))
        assertEquals(0, JSONObject(row.fieldCounts).getInt("latitude"))
        assertEquals("{\"2\":600}", row.assistSeconds)
        assertEquals(RideParser.PARSER_VERSION, row.parserVersion)
    }

    @Test fun a_newer_file_of_the_same_ride_replaces_it() = runTest {
        store.ingest(ride(502, n = 300), "early.proto")
        val id = db.rides().ride("TESTSERIAL0001", 502)!!.id
        assertEquals("updated", store.ingest(ride(502, n = 300, extra = 100), "later.proto").status)
        val row = db.rides().ride("TESTSERIAL0001", 502)!!
        assertEquals(id, row.id) // same ride, same id
        assertEquals(400, row.sampleCount)
        assertEquals("later.proto", row.sourceFile)
        assertEquals(1, store.count())
    }


    @Test fun not_a_ride_stores_nothing() = runTest {
        val junk = ByteArray(400) { 7 }
        assertThrows(RideParser.FormatException::class.java) { kotlinx.coroutines.runBlocking { store.ingest(junk, "junk") } }
        assertEquals(0, store.count())
        assertFalse(store.rawFile(LocalStore.sha256(junk)).exists())
    }

    @Test fun rebuild_after_a_parser_change() = runTest {
        store.ingest(ride(505), "a.proto")
        db.openHelper.writableDatabase.execSQL("UPDATE rides SET parser_version = 1, distance_km = 0")
        assertEquals(1, store.rebuildIfParserChanged())
        val row = db.rides().ride("TESTSERIAL0001", 505)!!
        assertEquals(RideParser.PARSER_VERSION, row.parserVersion)
        assertEquals(2.995, row.distanceKm, 1e-9)
        assertEquals(0, store.rebuildIfParserChanged())
    }

    @Test fun a_ride_summarized_again_is_sent_to_the_health_server_again_once() {
        val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            runCatching {
                while (true) server.accept().use { s ->
                    val input = s.getInputStream().buffered()
                    fun line(): String {
                        val b = StringBuilder()
                        while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }
                        return b.toString()
                    }
                    var length = 0
                    while (true) {
                        val l = line()
                        if (l.isEmpty()) break
                        if (l.startsWith("Content-Length:", true)) length = l.substringAfter(":").trim().toInt()
                    }
                    val body = ByteArray(length)
                    java.io.DataInputStream(input).readFully(body)
                    bodies += String(body)
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }.apply { start() }
        val prefs = io.github.pr0zak.avinoxsync.Prefs(context)
        val before = prefs.healthUrl
        try {
            prefs.healthUrl = "http://127.0.0.1:${server.localPort}"
            kotlinx.coroutines.runBlocking {
                store.ingest(ride(506), "a.proto")
                assertEquals(HealthPush.Result(1, 0), HealthPush.run(context, store = store))
                assertEquals(HealthPush.Result(0, 0), HealthPush.run(context, store = store))
                // As after an update: an older summary, and a sent list without parser versions.
                val row = db.rides().ride("TESTSERIAL0001", 506)!!
                db.openHelper.writableDatabase.execSQL("UPDATE rides SET parser_version = 2, rider_energy_kj = 999")
                val sent = JSONObject(db.rides().meta(HealthPush.LEDGER)!!).put("TESTSERIAL0001:506", row.rawSha256)
                db.rides().putMeta(MetaRow(HealthPush.LEDGER, sent.toString()))
                assertEquals(HealthPush.Result(1, 0), HealthPush.run(context, store = store))
                assertEquals(HealthPush.Result(0, 0), HealthPush.run(context, store = store))
            }
            assertEquals(2, bodies.size)
            assertEquals(JSONObject(bodies[0]).opt("rider_energy_kj"), JSONObject(bodies[1]).opt("rider_energy_kj"))
        } finally {
            prefs.healthUrl = before
            server.close()
            thread.join(2_000)
        }
    }

    @Test fun meta_values() = runTest {
        val dao = db.rides()
        assertNull(dao.meta("hr_max"))
        dao.putMeta(MetaRow("hr_max", "185"))
        assertEquals("185", dao.meta("hr_max"))
        dao.deleteMeta("hr_max")
        assertNull(dao.meta("hr_max"))
        assertNotNull(dao.rides())
    }

    @Test fun an_older_shorter_copy_does_not_replace_the_ride() = runTest {
        val full = ride(701, n = 300, extra = 100)
        val early = ride(701, n = 300)
        store.ingest(full, "bike:701")
        assertEquals("older", store.ingest(early, "cloud_ride_rec_TESTSERIAL0001_701.proto").status)
        val row = db.rides().ride("TESTSERIAL0001", 701)!!
        assertEquals(400, row.sampleCount)
        assertEquals(LocalStore.sha256(full), row.rawSha256)
        // The shorter copy is stored as a duplicate; the ride keeps the full file.
        assertEquals("duplicate", store.ingest(early, "again").status)
    }




}
