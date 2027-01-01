package com.vdelaar.mylibby

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vdelaar.mylibby.core.datastore.SettingsRepository
import com.vdelaar.mylibby.core.network.ApiProvider
import com.vdelaar.mylibby.core.security.TokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Needs a device: [TokenStore] encrypts with the Android Keystore. */
@RunWith(AndroidJUnit4::class)
class SessionRenewalInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tokens = TokenStore(context)
    private val renewals = AtomicInteger()

    /** A Grimmory whose access token "old" has expired. */
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { socket ->
        thread(isDaemon = true) {
            while (!socket.isClosed) runCatching {
                socket.accept().use { client ->
                    val input = client.getInputStream().bufferedReader()
                    val head = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                    val length = head.firstNotNullOfOrNull { Regex("(?i)content-length: (\\d+)").matchEntire(it)?.groupValues?.get(1)?.toInt() } ?: 0
                    repeat(length) { input.read() }
                    val (status, body) = when {
                        "/auth/refresh" in head.first() -> {
                            renewals.incrementAndGet()
                            "200 OK" to """{"accessToken":"new","refreshToken":"new-refresh"}"""
                        }
                        head.any { it.equals("Authorization: Bearer new", ignoreCase = true) } -> "200 OK" to "{}"
                        else -> "401 Unauthorized" to "{}"
                    }
                    client.getOutputStream().write(
                        "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(),
                    )
                }
            }
        }
    }

    @After fun tearDown() {
        server.close()
        tokens.clearTokens()
    }

    @Test fun anExpiredSessionIsOnlyRenewedWhileTheAppIsOpen() {
        val url = "http://127.0.0.1:${server.localPort}/"
        val settings = SettingsRepository(context, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        var open = false
        val api = ApiProvider(context, settings, tokens, isOpen = { open })
        runBlocking { settings.updateServer { it.copy(grimmoryUrl = url) } }
        while (settings.server.value.grimmoryUrl != url) Thread.sleep(20)
        tokens.saveTokens("old", "old-refresh")
        fun get() = api.grimmoryClient.newCall(Request.Builder().url(url + "api/v1/books").build()).execute().use { it.code }

        assertThrows(IOException::class.java) { get() }
        assertEquals("renewals in the background", 0, renewals.get())
        assertEquals("old-refresh", tokens.refreshToken)
        assertTrue(api.renewalPending)

        open = true
        assertEquals(200, get())
        assertEquals(1, renewals.get())
        assertEquals("new-refresh", tokens.refreshToken)
        assertFalse(api.renewalPending)
    }
}
