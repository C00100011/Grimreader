package com.vdelaar.mylibby.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * Getting through a proxy or tunnel that sits in front of the server (Cloudflare Tunnel / Access, Pangolin, a reverse
 * proxy with client certificates): extra request headers such as an access token, and an optional client certificate
 * (mTLS). Both are optional and off by default; with nothing configured no request changes.
 */
@Serializable
data class GatewayHeader(val name: String, val value: String)

/** Where the secrets live: the encrypted [com.vdelaar.mylibby.core.security.TokenStore] (a fake in tests). */
interface GatewayStorage {
    /** The extra headers as JSON. */
    var gatewayHeaders: String?
    /** The client certificate and its private key as a PKCS#12 file (Base64). */
    var gatewayCertificate: String?
    var gatewayCertificatePassword: String?
}

/** What the screens show about the stored client certificate (never the key). */
data class ClientCertInfo(val subject: String, val issuer: String, val validUntil: Long) {
    val expired: Boolean get() = validUntil < System.currentTimeMillis()
}

data class GatewayState(val headers: List<GatewayHeader> = emptyList(), val certificate: ClientCertInfo? = null) {
    val configured: Boolean get() = headers.isNotEmpty() || certificate != null
}

enum class HeaderProblem { EMPTY_NAME, INVALID_NAME, RESERVED, INVALID_VALUE, DUPLICATE }

enum class CertProblem { WRONG_PASSWORD, NOT_A_CERTIFICATE, NO_KEY, TOO_LARGE }

object GatewayRules {
    /** Headers the app (or HTTP itself) owns: letting a user override them would break the sign-in or the request framing. */
    private val reserved = setOf("authorization", "host", "content-length", "content-type", "transfer-encoding", "connection", "upgrade")

    /** HTTP token characters (RFC 9110 5.6.2). */
    private val tokenChars = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$")

    const val MAX_CERT_BYTES = 256 * 1024

    fun validate(header: GatewayHeader, others: List<GatewayHeader> = emptyList()): HeaderProblem? {
        val name = header.name.trim()
        return when {
            name.isEmpty() -> HeaderProblem.EMPTY_NAME
            !tokenChars.matches(name) -> HeaderProblem.INVALID_NAME
            name.lowercase() in reserved -> HeaderProblem.RESERVED
            !validValue(header.value.trim()) -> HeaderProblem.INVALID_VALUE
            others.any { it.name.trim().equals(name, ignoreCase = true) } -> HeaderProblem.DUPLICATE
            else -> null
        }
    }

    /** What OkHttp accepts in a header value: printable ASCII and tabs. */
    fun validValue(value: String): Boolean = value.all { it == '\t' || it in ' '..'~' }

    /** The usable headers of an edited list: trimmed, complete (name and value) and valid; first one wins on duplicates. */
    fun usable(rows: List<GatewayHeader>): List<GatewayHeader> {
        val out = mutableListOf<GatewayHeader>()
        for (r in rows) {
            val h = GatewayHeader(r.name.trim(), r.value.trim())
            if (h.name.isEmpty() || h.value.isEmpty()) continue
            if (validate(h, out) == null) out += h
        }
        return out
    }

    /** Presets for common setups: the header names are fixed, the user pastes the values. */
    val presets: List<Pair<String, List<String>>> = listOf(
        "Cloudflare Access" to listOf("CF-Access-Client-Id", "CF-Access-Client-Secret"),
        "Pangolin" to listOf("P-Access-Token-Id", "P-Access-Token"),
    )
}

class GatewayAuth(private val storage: GatewayStorage) {

    private class Identity(val key: PrivateKey, val chain: Array<X509Certificate>) {
        val info = ClientCertInfo(
            subject = chain[0].subjectX500Principal.name,
            issuer = chain[0].issuerX500Principal.name,
            validUntil = chain[0].notAfter.time,
        )
    }

    /** Called after the client certificate was added, replaced or removed (connections and TLS sessions must start over). */
    @Volatile var onCertificateChanged: (() -> Unit)? = null

    @Volatile private var identity: Identity? = loadIdentity()
    @Volatile private var headers: List<GatewayHeader> = loadHeaders()

    private val _state = MutableStateFlow(GatewayState(headers, identity?.info))
    val state: StateFlow<GatewayState> = _state.asStateFlow()

    /**
     * Stores the usable rows of [rows] (see [GatewayRules.usable]); incomplete or invalid rows are simply not used.
     * Returns what was stored.
     */
    fun setHeaders(rows: List<GatewayHeader>): List<GatewayHeader> {
        val usable = GatewayRules.usable(rows)
        headers = usable
        storage.gatewayHeaders = if (usable.isEmpty()) null else json.encodeToString(ListSerializer(GatewayHeader.serializer()), usable)
        publish()
        return usable
    }

    /** Reads a PKCS#12 (.p12 / .pfx) file and, when it holds a private key and certificate, keeps it. */
    fun importCertificate(bytes: ByteArray, password: CharArray): Result<ClientCertInfo> {
        if (bytes.size > GatewayRules.MAX_CERT_BYTES) return Result.failure(CertException(CertProblem.TOO_LARGE))
        val parsed = try {
            parse(bytes, password)
        } catch (e: CertException) {
            return Result.failure(e)
        }
        storage.gatewayCertificate = java.util.Base64.getEncoder().encodeToString(bytes)
        storage.gatewayCertificatePassword = String(password)
        identity = parsed
        publish()
        onCertificateChanged?.invoke()
        return Result.success(parsed.info)
    }

    fun removeCertificate() {
        storage.gatewayCertificate = null
        storage.gatewayCertificatePassword = null
        identity = null
        publish()
        onCertificateChanged?.invoke()
    }

    /** [request] with the extra headers added (replacing a header of the same name). */
    fun withHeaders(request: Request): Request {
        val list = headers
        if (list.isEmpty()) return request
        return request.newBuilder().apply { list.forEach { header(it.name, it.value) } }.build()
    }

    /** Presents the stored client certificate when a server asks for one that it would accept; nothing otherwise. */
    val keyManager: X509ExtendedKeyManager = object : X509ExtendedKeyManager() {
        private fun alias(keyTypes: Array<out String>?, issuers: Array<out Principal>?): String? {
            val id = identity ?: return null
            return if (keyTypeMatches(id.key.algorithm, keyTypes) && issuerMatches(id.chain, issuers)) ALIAS else null
        }

        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias(keyType, issuers)
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias(keyType, issuers)
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            alias(keyType?.let { arrayOf(it) }, issuers)?.let { arrayOf(it) }

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == ALIAS) identity?.chain else null
        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) identity?.key else null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    private fun publish() { _state.value = GatewayState(headers, identity?.info) }

    private fun loadHeaders(): List<GatewayHeader> = runCatching {
        GatewayRules.usable(json.decodeFromString(ListSerializer(GatewayHeader.serializer()), storage.gatewayHeaders ?: return emptyList()))
    }.getOrDefault(emptyList())

    private fun loadIdentity(): Identity? = runCatching {
        val b64 = storage.gatewayCertificate ?: return null
        parse(java.util.Base64.getDecoder().decode(b64), (storage.gatewayCertificatePassword ?: "").toCharArray())
    }.getOrNull()

    class CertException(val problem: CertProblem) : Exception(problem.name)

    private fun parse(bytes: ByteArray, password: CharArray): Identity {
        val store = try {
            KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(bytes), password) }
        } catch (e: IOException) {
            // A wrong password and a damaged file both surface as IOException; the cause tells them apart.
            val wrongPassword = generateSequence<Throwable>(e) { it.cause }.any { it is java.security.UnrecoverableKeyException || it.message?.contains("password", true) == true }
            throw CertException(if (wrongPassword) CertProblem.WRONG_PASSWORD else CertProblem.NOT_A_CERTIFICATE)
        } catch (_: Exception) {
            throw CertException(CertProblem.NOT_A_CERTIFICATE)
        }
        val alias = store.aliases().toList().firstOrNull { store.isKeyEntry(it) } ?: throw CertException(CertProblem.NO_KEY)
        val key = try { store.getKey(alias, password) as? PrivateKey } catch (_: Exception) { throw CertException(CertProblem.WRONG_PASSWORD) }
            ?: throw CertException(CertProblem.NO_KEY)
        val chain = store.getCertificateChain(alias)?.filterIsInstance<X509Certificate>()?.toTypedArray()
        if (chain.isNullOrEmpty()) throw CertException(CertProblem.NO_KEY)
        return Identity(key, chain)
    }

    companion object {
        private const val ALIAS = "grimreader-client"
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        /** Key types a server lists ("RSA", "EC", "EC_EC", "RSASSA-PSS"…) against the algorithm of our key. */
        internal fun keyTypeMatches(algorithm: String, keyTypes: Array<out String>?): Boolean {
            if (keyTypes.isNullOrEmpty()) return true
            val a = algorithm.uppercase()
            return keyTypes.any { t ->
                val u = t.uppercase()
                u == a || u.startsWith(a + "_") || (a == "RSA" && u == "RSASSA-PSS") || (a == "EC" && u == "ECDSA")
            }
        }

        /** An empty list of accepted issuers means "any"; otherwise one of the certificate chain's issuers must be listed. */
        internal fun issuerMatches(chain: Array<X509Certificate>, issuers: Array<out Principal>?): Boolean {
            if (issuers.isNullOrEmpty()) return true
            return chain.any { c -> issuers.any { it.name == c.issuerX500Principal.name || it == c.issuerX500Principal } }
        }
    }
}

/**
 * Which servers the proxy / tunnel settings go to: the saved Grimmory server and any server a sign-in is being tried on,
 * and nobody else (no covers from other sites, no Hardcover, no OpenLibrary). It is a network interceptor, so it also
 * looks at every redirect hop on its own: a redirect to another host (a proxy's login page) never receives the token.
 */
class GatewayScope(private val gateway: GatewayAuth, private val savedServer: () -> HttpUrl?) {
    private val known: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun key(url: HttpUrl) = "${url.host}:${url.port}"

    /** A server a Grimmory API is created for, e.g. the address typed in the sign-in (not saved yet). */
    fun remember(url: HttpUrl) { known += key(url) }

    fun covers(url: HttpUrl): Boolean = savedServer()?.let { key(it) == key(url) } == true || key(url) in known

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        chain.proceed(if (covers(req.url)) gateway.withHeaders(req) else req)
    }
}
