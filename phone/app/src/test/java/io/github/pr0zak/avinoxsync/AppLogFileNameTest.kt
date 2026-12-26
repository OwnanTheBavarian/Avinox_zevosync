package io.github.pr0zak.avinoxsync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Filename formatting for saved diagnostics logs. */
class AppLogFileNameTest {
    @Test fun formats_local_date_and_24h_time() {
        val t = Instant.parse("2026-01-05T08:05:42Z").toEpochMilli()
        assertEquals("zevosync-log-20260105-0805.txt", AppLog.fileName(nowMs = t, zone = ZoneId.of("UTC")))
    }

    @Test fun uses_given_local_timezone() {
        val t = Instant.parse("2026-12-19T23:49:10Z").toEpochMilli()
        assertEquals("zevosync-log-20261219-1749.txt", AppLog.fileName(nowMs = t, zone = ZoneId.of("America/Chicago")))
        assertEquals("zevosync-log-20261220-0849.txt", AppLog.fileName(nowMs = t, zone = ZoneId.of("Asia/Tokyo")))
    }

    @Test fun a_long_log_is_copied_with_its_header_and_newest_lines() {
        val short = "ZevoSync\n----\nline\n"
        assertEquals(short, AppLog.forClipboard(short))
        val long = "ZevoSync\n----\n" + (1..100).joinToString("\n") { "line $it" }
        assertEquals("ZevoSync\n----\n(older lines left out)\nline 99\nline 100", AppLog.forClipboard(long, max = 20))
    }
}
