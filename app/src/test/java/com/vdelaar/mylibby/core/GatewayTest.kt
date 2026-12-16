package com.vdelaar.mylibby.core

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsServer
import com.vdelaar.mylibby.core.network.CertProblem
import com.vdelaar.mylibby.core.network.GatewayAuth
import com.vdelaar.mylibby.core.network.GatewayHeader
import com.vdelaar.mylibby.core.network.GatewayRules
import com.vdelaar.mylibby.core.network.GatewayScope
import com.vdelaar.mylibby.core.network.GatewayStorage
import com.vdelaar.mylibby.core.network.HeaderProblem
import com.vdelaar.mylibby.core.network.PinnedTrust
import com.vdelaar.mylibby.core.network.sha256
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory

private class FakeStorage : GatewayStorage {
    override var gatewayHeaders: String? = null
    override var gatewayCertificate: String? = null
    override var gatewayCertificatePassword: String? = null
}

/**
 * Throwaway certificates, made fresh for every test run so no private key has to live in the repository: a CA with a
 * server and client certificates of its own, and one client certificate from a different CA. Passwords are "secret".
 */
private object TestCerts {
    private val ca = authority("Grimreader Test CA")
    private val server = issue("localhost", ca) { addSubjectAlternativeName("localhost") }
    private val client = issue("Grimreader Test Phone", ca)
    private val ecClient = issue("EC Phone", ca) { ecdsa256() }
    private val otherCa = authority("Some Other CA")
    private val otherClient = issue("Stranger", otherCa)

    private val files: Map<String, ByteArray> = mapOf(
        "ca.pem" to ca.certificatePem().toByteArray(),
        "server.p12" to pkcs12(server, ca),
        "client.p12" to pkcs12(client, ca),
        // the older encryption that `openssl pkcs12 -legacy` and many tools still write
        "client-legacy.p12" to legacy { pkcs12(client, ca) },
        "client-ec.p12" to pkcs12(ecClient, ca),
        "other-client.p12" to pkcs12(otherClient, otherCa),
        "cert-only.p12" to store { setCertificateEntry("client", client.certificate) },
    )

    operator fun get(name: String): ByteArray = files.getValue(name)

    private fun authority(name: String) = HeldCertificate.Builder().commonName(name).certificateAuthority(0).build()

    private fun issue(name: String, by: HeldCertificate, extra: HeldCertificate.Builder.() -> Unit = { rsa2048() }) =
        HeldCertificate.Builder().commonName(name).signedBy(by).apply(extra).build()

    private fun pkcs12(cert: HeldCertificate, issuer: HeldCertificate) = store {
        setKeyEntry("key", cert.keyPair.private, "secret".toCharArray(), arrayOf(cert.certificate, issuer.certificate))
    }

    private fun store(fill: KeyStore.() -> Unit): ByteArray {
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null); fill() }
        return ByteArrayOutputStream().also { ks.store(it, "secret".toCharArray()) }.toByteArray()
    }

    private fun legacy(make: () -> ByteArray): ByteArray {
        System.setProperty("keystore.pkcs12.legacy", "true")
        return try { make() } finally { System.clearProperty("keystore.pkcs12.legacy") }
    }
}

private fun resource(name: String): ByteArray = TestCerts[name]

class GatewayTest {
    private val servers = mutableListOf<HttpServer>()

    @After fun stop() { servers.forEach { it.stop(0) } }

    // ---- header rules ------------------------------------------------------------------------------------------

    @Test fun validatesHeaderNamesAndValues() {
        assertNull(GatewayRules.validate(GatewayHeader("CF-Access-Client-Id", "abc.access")))
        assertNull(GatewayRules.validate(GatewayHeader("  X-Token ", " v ")))
        assertEquals(HeaderProblem.EMPTY_NAME, GatewayRules.validate(GatewayHeader(" ", "v")))
        assertEquals(HeaderProblem.INVALID_NAME, GatewayRules.validate(GatewayHeader("Bad Name", "v")))
        assertEquals(HeaderProblem.INVALID_NAME, GatewayRules.validate(GatewayHeader("X:Token", "v")))
        assertEquals(HeaderProblem.INVALID_NAME, GatewayRules.validate(GatewayHeader("Tökén", "v")))
        assertEquals(HeaderProblem.RESERVED, GatewayRules.validate(GatewayHeader("authorization", "Bearer x")))
        assertEquals(HeaderProblem.RESERVED, GatewayRules.validate(GatewayHeader("Host", "evil")))
        assertEquals(HeaderProblem.RESERVED, GatewayRules.validate(GatewayHeader("Content-Length", "1")))
        assertEquals(HeaderProblem.INVALID_VALUE, GatewayRules.validate(GatewayHeader("X-A", "line\nbreak")))
        assertEquals(HeaderProblem.INVALID_VALUE, GatewayRules.validate(GatewayHeader("X-A", "tökén")))
        assertEquals(HeaderProblem.DUPLICATE, GatewayRules.validate(GatewayHeader("x-a", "2"), listOf(GatewayHeader("X-A", "1"))))
    }

    @Test fun usableKeepsOnlyCompleteValidRowsFirstWins() {
        val rows = listOf(
            GatewayHeader(" X-A ", " 1 "), GatewayHeader("X-B", ""), GatewayHeader("", "v"), GatewayHeader("x-a", "2"),
            GatewayHeader("Authorization", "x"), GatewayHeader("X-C", "3"),
        )
        assertEquals(listOf(GatewayHeader("X-A", "1"), GatewayHeader("X-C", "3")), GatewayRules.usable(rows))
    }

    @Test fun presetsUseTheDocumentedHeaderNames() {
        val p = GatewayRules.presets.toMap()
        assertEquals(listOf("CF-Access-Client-Id", "CF-Access-Client-Secret"), p["Cloudflare Access"])
        assertEquals(listOf("P-Access-Token-Id", "P-Access-Token"), p["Pangolin"])
        // every preset name is acceptable as a header name
        p.values.flatten().forEach { assertNull(GatewayRules.validate(GatewayHeader(it, "v"))) }
    }

    // ---- storage -----------------------------------------------------------------------------------------------

    @Test fun nothingConfiguredChangesNothing() {
        val g = GatewayAuth(FakeStorage())
        assertFalse(g.state.value.configured)
        val req = Request.Builder().url("https://books.example.com/api").header("Accept", "x").build()
        assertEquals(req.headers, g.withHeaders(req).headers)
    }

    @Test fun headersArePersistedAndReloaded() {
        val store = FakeStorage()
        val g = GatewayAuth(store)
        val kept = g.setHeaders(listOf(GatewayHeader("CF-Access-Client-Id", "id"), GatewayHeader("CF-Access-Client-Secret", "secret"), GatewayHeader("Bad Name", "x")))
        assertEquals(2, kept.size)
        assertNotNull(store.gatewayHeaders)
        val reloaded = GatewayAuth(store)
        assertEquals(kept, reloaded.state.value.headers)
        val req = reloaded.withHeaders(Request.Builder().url("https://books.example.com/").build())
        assertEquals("id", req.header("CF-Access-Client-Id"))
        assertEquals("secret", req.header("CF-Access-Client-Secret"))
        // clearing removes the stored value completely
        reloaded.setHeaders(emptyList())
        assertNull(store.gatewayHeaders)
        assertFalse(GatewayAuth(store).state.value.configured)
    }

    @Test fun corruptStoredHeadersAreIgnored() {
        val store = FakeStorage().apply { gatewayHeaders = "{not json" }
        assertTrue(GatewayAuth(store).state.value.headers.isEmpty())
    }

    @Test fun customHeaderReplacesTheSameHeaderOfTheRequest() {
        val g = GatewayAuth(FakeStorage()).apply { setHeaders(listOf(GatewayHeader("X-Token", "new"))) }
        val req = g.withHeaders(Request.Builder().url("https://a.b/").header("X-Token", "old").build())
        assertEquals(listOf("new"), req.headers.values("X-Token"))
    }

    // ---- certificate import ------------------------------------------------------------------------------------

    @Test fun importsPkcs12AndReloadsIt() {
        val store = FakeStorage()
        val g = GatewayAuth(store)
        val info = g.importCertificate(resource("client.p12"), "secret".toCharArray()).getOrThrow()
        assertTrue(info.subject.contains("Grimreader Test Phone"))
        assertFalse(info.expired)
        assertNotNull(store.gatewayCertificate)
        assertEquals(info, GatewayAuth(store).state.value.certificate)
        g.removeCertificate()
        assertNull(store.gatewayCertificate)
        assertNull(store.gatewayCertificatePassword)
        assertNull(GatewayAuth(store).state.value.certificate)
    }

    @Test fun importsLegacyAndEllipticCurveFiles() {
        assertTrue(GatewayAuth(FakeStorage()).importCertificate(resource("client-legacy.p12"), "secret".toCharArray()).isSuccess)
        assertTrue(GatewayAuth(FakeStorage()).importCertificate(resource("client-ec.p12"), "secret".toCharArray()).isSuccess)
    }

    private fun problem(r: Result<*>) = (r.exceptionOrNull() as GatewayAuth.CertException).problem

    @Test fun rejectsBadCertificateInputWithAReason() {
        val g = GatewayAuth(FakeStorage())
        assertEquals(CertProblem.WRONG_PASSWORD, problem(g.importCertificate(resource("client.p12"), "nope".toCharArray())))
        assertEquals(CertProblem.NOT_A_CERTIFICATE, problem(g.importCertificate(resource("ca.pem"), "".toCharArray())))
        assertEquals(CertProblem.NOT_A_CERTIFICATE, problem(g.importCertificate(ByteArray(0), "".toCharArray())))
        assertEquals(CertProblem.NO_KEY, problem(g.importCertificate(resource("cert-only.p12"), "secret".toCharArray())))
        assertEquals(CertProblem.TOO_LARGE, problem(g.importCertificate(ByteArray(GatewayRules.MAX_CERT_BYTES + 1), "".toCharArray())))
        assertNull("a failed import must not leave anything behind", g.state.value.certificate)
    }

    @Test fun aFailedImportKeepsThePreviousCertificate() {
        val g = GatewayAuth(FakeStorage())
        g.importCertificate(resource("client.p12"), "secret".toCharArray()).getOrThrow()
        g.importCertificate(resource("client.p12"), "wrong".toCharArray())
        assertTrue(g.state.value.certificate!!.subject.contains("Grimreader Test Phone"))
    }

    // ---- which server gets the headers -------------------------------------------------------------------------

    private fun plainServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { ex -> handler(ex); ex.close() }
            start(); servers += this
        }

    private fun com.sun.net.httpserver.HttpExchange.reply(body: String, code: Int = 200) {
        val b = body.toByteArray(); sendResponseHeaders(code, b.size.toLong()); responseBody.write(b)
    }

    @Test fun headersGoToTheGrimmoryServerOnlyAndNeverFollowARedirectElsewhere() {
        val seenByOther = mutableListOf<String?>()
        val other = plainServer { ex -> seenByOther += ex.requestHeaders.getFirst("X-Token"); ex.reply("other") }
        val otherUrl = "http://127.0.0.1:${other.address.port}/landing"
        val seenByServer = mutableListOf<String?>()
        val server = plainServer { ex ->
            seenByServer += ex.requestHeaders.getFirst("X-Token")
            if (ex.requestURI.path == "/redirect") { ex.responseHeaders.add("Location", otherUrl); ex.reply("", 302) } else ex.reply("ok")
        }
        val serverUrl = "http://127.0.0.1:${server.address.port}/".toHttpUrl()

        val gateway = GatewayAuth(FakeStorage()).apply { setHeaders(listOf(GatewayHeader("X-Token", "secret"))) }
        val scope = GatewayScope(gateway) { serverUrl }
        val client = OkHttpClient.Builder().addNetworkInterceptor(scope.interceptor).build()

        client.newCall(Request.Builder().url(serverUrl.resolve("/api")!!).build()).execute().use { assertEquals("ok", it.body.string()) }
        assertEquals(listOf<String?>("secret"), seenByServer)

        // a redirect to another server: that server must not get the token
        client.newCall(Request.Builder().url(serverUrl.resolve("/redirect")!!).build()).execute().use { assertEquals("other", it.body.string()) }
        assertEquals(listOf<String?>(null), seenByOther)

        // a request that goes straight to another server: no token either
        client.newCall(Request.Builder().url(otherUrl).build()).execute().use { it.body.string() }
        assertEquals(listOf<String?>(null, null), seenByOther)
    }

    @Test fun aServerBeingSignedInToIsCoveredBeforeItIsSaved() {
        val seen = mutableListOf<String?>()
        val server = plainServer { ex -> seen += ex.requestHeaders.getFirst("X-Token"); ex.reply("ok") }
        val url = "http://127.0.0.1:${server.address.port}/".toHttpUrl()
        val gateway = GatewayAuth(FakeStorage()).apply { setHeaders(listOf(GatewayHeader("X-Token", "t"))) }
        val scope = GatewayScope(gateway) { null } // nothing saved yet
        val client = OkHttpClient.Builder().addNetworkInterceptor(scope.interceptor).build()
        client.newCall(Request.Builder().url(url).build()).execute().close()
        assertEquals(listOf<String?>(null), seen)
        scope.remember(url)
        client.newCall(Request.Builder().url(url).build()).execute().close()
        assertEquals(listOf<String?>(null, "t"), seen)
    }

    // ---- mutual TLS against a real TLS server -----------------------------------------------------------------

    private fun ks(bytes: ByteArray, pass: String) = KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(), pass.toCharArray()) }

    /** An HTTPS server that insists on a client certificate issued by the test CA. */
    private fun mtlsServer(seenSubjects: MutableList<String?>): HttpsServer {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks(resource("server.p12"), "secret"), "secret".toCharArray()) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            val ca = CertificateFactory.getInstance("X.509").generateCertificate(resource("ca.pem").inputStream())
            init(KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("ca", ca) })
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, tmf.trustManagers, null) }
        return HttpsServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            httpsConfigurator = object : HttpsConfigurator(ctx) {
                override fun configure(params: HttpsParameters) { params.needClientAuth = true }
            }
            createContext("/") { ex ->
                val subject = (ex as com.sun.net.httpserver.HttpsExchange).sslSession.peerCertificates.let { (it[0] as X509Certificate).subjectX500Principal.name }
                seenSubjects += subject
                ex.reply("hello $subject"); ex.close()
            }
            start(); servers += this
        }
    }

    /** The app's own TLS setup (PinnedTrust, with the test server's certificate pinned), as ApiProvider builds it. */
    private fun mtlsClient(gateway: GatewayAuth, trustHolder: MutableList<PinnedTrust> = mutableListOf()): OkHttpClient {
        val serverCert = ks(resource("server.p12"), "secret").let { it.getCertificate(it.aliases().toList().first()) as X509Certificate }
        val pinned = PinnedTrust({ setOf(serverCert.sha256()) }, arrayOf(gateway.keyManager))
        trustHolder += pinned
        gateway.onCertificateChanged = { pinned.resetSessions() }
        return OkHttpClient.Builder().sslSocketFactory(pinned.sslSocketFactory, pinned.trustManager).hostnameVerifier(pinned.hostnameVerifier).build()
    }

    @Test fun clientCertificateIsPresentedToAServerThatRequiresOne() {
        val subjects = mutableListOf<String?>()
        val server = mtlsServer(subjects)
        val url = "https://localhost:${server.address.port}/"
        val gateway = GatewayAuth(FakeStorage())
        gateway.importCertificate(resource("client.p12"), "secret".toCharArray()).getOrThrow()
        mtlsClient(gateway).newCall(Request.Builder().url(url).build()).execute().use {
            assertTrue(it.body.string().contains("Grimreader Test Phone"))
        }
        assertTrue(subjects.single()!!.contains("Grimreader Test Phone"))
    }

    @Test fun ellipticCurveCertificateWorksToo() {
        val subjects = mutableListOf<String?>()
        val server = mtlsServer(subjects)
        val gateway = GatewayAuth(FakeStorage())
        gateway.importCertificate(resource("client-ec.p12"), "secret".toCharArray()).getOrThrow()
        mtlsClient(gateway).newCall(Request.Builder().url("https://localhost:${server.address.port}/").build()).execute().use { it.body.string() }
        assertTrue(subjects.single()!!.contains("EC Phone"))
    }

    @Test fun withoutACertificateTheServerRefusesTheHandshake() {
        val server = mtlsServer(mutableListOf())
        try {
            mtlsClient(GatewayAuth(FakeStorage())).newCall(Request.Builder().url("https://localhost:${server.address.port}/").build()).execute().close()
            fail("expected the handshake to fail")
        } catch (e: IOException) {
            assertTrue("got ${e.javaClass}", e is SSLException || e.cause is SSLException || e.message.orEmpty().isNotEmpty())
        }
    }

    @Test fun aCertificateFromAnotherAuthorityIsNotOffered() {
        val subjects = mutableListOf<String?>()
        val server = mtlsServer(subjects)
        val gateway = GatewayAuth(FakeStorage())
        gateway.importCertificate(resource("other-client.p12"), "secret".toCharArray()).getOrThrow()
        try {
            mtlsClient(gateway).newCall(Request.Builder().url("https://localhost:${server.address.port}/").build()).execute().close()
            fail("expected the handshake to fail")
        } catch (_: IOException) {
        }
        assertTrue("the server must never have seen the wrong certificate", subjects.isEmpty())
    }

    @Test fun removingTheCertificateStopsPresentingIt() {
        val subjects = mutableListOf<String?>()
        val server = mtlsServer(subjects)
        val gateway = GatewayAuth(FakeStorage())
        gateway.importCertificate(resource("client.p12"), "secret".toCharArray()).getOrThrow()
        val client = mtlsClient(gateway)
        val url = "https://localhost:${server.address.port}/"
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
        gateway.removeCertificate() // also starts TLS sessions over, so the old identity cannot be resumed
        client.connectionPool.evictAll()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().close()
            fail("expected the handshake to fail after the certificate was removed")
        } catch (_: IOException) {
        }
    }
}
