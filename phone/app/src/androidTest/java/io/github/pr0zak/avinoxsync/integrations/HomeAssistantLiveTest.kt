package io.github.pr0zak.avinoxsync.integrations

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.pr0zak.avinoxsync.AppLog
import io.github.pr0zak.avinoxsync.Prefs
import io.github.pr0zak.avinoxsync.SecretStore
import io.github.pr0zak.avinoxsync.Syncer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Connects to the Home Assistant named by the `haUrl` and `haToken` arguments, syncs and disconnects (skipped without them). */
@RunWith(AndroidJUnit4::class)
class HomeAssistantLiveTest {
    @Test fun connects_sends_after_a_sync_and_disconnects() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("haUrl")
        val token = args.getString("haToken")
        assumeTrue(url != null && token != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Prefs(context)
        val id = prefs.haDeviceId
        try {
            assertTrue(HomeAssistant.connect(context, url!!, token!!).ok)
            assertEquals("the same device when connecting again", id, prefs.haDeviceId)
            assertEquals(0L, prefs.haSentAt)
            Syncer.run(context)
            assertEquals("", prefs.haError)
            assertTrue("a sync sends the values", prefs.haSentAt > 0)
            assertTrue(HomeAssistant.test(context, "", "").ok)

            val hook = SecretStore(context).get(SecretStore.HA_WEBHOOK)!!
            val log = AppLog.report(context)
            assertFalse("the log has no webhook ID", hook in log)
            assertFalse("the log has no token", token in log)

            // A webhook ID Home Assistant does not know: what it answers after the device is deleted there.
            SecretStore(context).put(SecretStore.HA_WEBHOOK, "0".repeat(64))
            assertEquals(HomeAssistant.NOT_KNOWN, HomeAssistant.run(context))
            assertFalse(HomeAssistant.test(context, "", "").ok)
        } finally {
            HomeAssistant.disconnect(context)
        }
        assertFalse(HomeAssistant.connected(context))
    }
}
