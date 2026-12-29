package io.github.pr0zak.avinoxsync.integrations

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

class HomeAssistantSignInTest {
    private fun code(line: String) = HomeAssistantSignIn.codeFrom(line, "st-1")

    @Test fun only_our_page_with_our_state_gives_the_code() {
        assertEquals("a b", code("GET /home-assistant?code=a%20b&state=st-1 HTTP/1.1"))
        assertEquals("x", code("GET /home-assistant?auth_callback=1&code=x&state=st-1 HTTP/1.1"))
        assertNull("another sign-in", code("GET /home-assistant?code=x&state=other HTTP/1.1"))
        assertNull("no state", code("GET /home-assistant?code=x HTTP/1.1"))
        assertNull("no code", code("GET /home-assistant?state=st-1 HTTP/1.1"))
        assertNull(code("GET /favicon.ico HTTP/1.1"))
        assertNull(code("POST /home-assistant?code=x&state=st-1 HTTP/1.1"))
        assertNull(code("GET /home-assistant?code=%zz&state=st-1 HTTP/1.1"))
        assertNull(code(""))
    }

    /** The example of RFC 7636, appendix B. */
    @Test fun challenge_as_the_standard_has_it() = assertEquals(
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        HomeAssistantSignIn.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
    )

    @Test fun the_sign_in_address_is_encoded() {
        val u = HomeAssistantSignIn.authorizeUrl("http://ha:8123", "http://127.0.0.1:4000/", "s", "c")
        assertTrue(u, "client_id=http%3A%2F%2F127.0.0.1%3A4000%2F&redirect_uri=http%3A%2F%2F127.0.0.1%3A4000%2Fhome-assistant&" in u)
    }

    @Test fun waits_past_other_requests_for_the_code() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val got = async { withTimeout(10_000) { HomeAssistantSignIn.waitForCode(server, "st-1") } }
            fun get(path: String) = (URL("http://127.0.0.1:${server.localPort}$path").openConnection() as HttpURLConnection).responseCode
            withContext(Dispatchers.IO) {
                Socket("127.0.0.1", server.localPort).close() // opened ahead of time and not used
                assertEquals(404, get("/favicon.ico"))
                assertEquals(404, get("/home-assistant?code=x&state=other"))
                assertEquals(200, get("/home-assistant?code=good&state=st-1"))
            }
            assertEquals("good", got.await())
        }
    }

    @Test fun a_cancelled_sign_in_stops_waiting() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val job = async { HomeAssistantSignIn.waitForCode(server, "s") }
            kotlinx.coroutines.delay(100)
            withTimeout(3_000) { job.cancelAndJoin() }
        }
    }

    private fun found(txt: Map<String, String>, host: String?) = HomeAssistantFinder.found(txt, host, 8123, "Home")

    @Test fun the_address_home_assistant_gives_comes_first() {
        assertEquals("https://ha.example", found(mapOf("internal_url" to "https://ha.example/", "location_name" to "Cabin"), "192.168.1.5")?.url)
        assertEquals("Cabin", found(mapOf("location_name" to "Cabin"), "192.168.1.5")?.name)
        assertEquals(HomeAssistantFinder.Found("Home", "http://192.168.1.5:8123"), found(mapOf("internal_url" to ""), "192.168.1.5"))
        assertNull(found(emptyMap(), "fe80::1"))
        assertNull(found(mapOf("internal_url" to "ftp://x"), null))
    }
}
