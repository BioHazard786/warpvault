package info.warplabs.warpvault.vault

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

const val DEFAULT_SERVER = "https://vault.warplabs.info"

/** Server limits from GET /api/info. */
data class Info(
    val version: String,
    val maxSecretSizeMb: Long,
    val allowedExpiries: List<String>,
    val defaultExpiry: String,
    val authRequired: Boolean,
    /** This phone's address as the server sees it; IP-locked secrets are checked against it. Empty on old servers. */
    val clientIp: String = "",
    /** Most views a secret can allow; 0 when the server has no view limits. */
    val maxViews: Int = 0,
)

/** Answer to storing a blob. [burn]: it has a view limit ([maxViews], 1 for classic burn) and dies on its last view. */
data class Created(
    val id: String, val deleteToken: String, val createdAt: String, val expiresAt: String, val burn: Boolean,
    val maxViews: Int = if (burn) 1 else 0, val ipLocked: Boolean = false,
)

/**
 * Public details of a secret. Reading them never burns it. [viewsLeft] is 0 without a view limit. When the sender
 * locked it to addresses this phone isn't on, [ipAllowed] is false and [clientIp] is the address the server saw.
 */
data class Meta(
    val sizeBytes: Long, val burn: Boolean, val passphrase: Boolean, val expiresAt: String,
    val viewsLeft: Int = if (burn) 1 else 0, val ipLocked: Boolean = false, val ipAllowed: Boolean = true, val clientIp: String = "",
)

/** A downloaded blob. [destroyed]: this was its last view, so the server no longer has it. */
class Opened(val blob: ByteArray, val destroyed: Boolean)

/** What the sender learns about their own secret: how often it was opened, and whether it is gone. */
data class Stats(val views: Int, val maxViews: Int, val gone: Boolean)

/** A share link split up: https://host/v/<id>#<key>. [key] is empty when the link has no fragment. */
data class Link(val server: String, val id: String, val key: String)

/** The secret is unknown or expired (404), or already burned or destroyed (410). */
class GoneException(val status: Int) : IOException("This secret is gone (HTTP $status)")

/** The sender locked the secret to other IP addresses (403). Nothing was used up. */
class IpLockedException(val clientIp: String) : IOException(
    "This secret only opens from other networks. You're connecting from ${clientIp.ifEmpty { "an unknown address" }}.",
)

private val loopback = setOf("127.0.0.1", "localhost")

private fun origin(uri: URI): String? {
    val scheme = uri.scheme?.lowercase()
    val host = uri.host?.lowercase() ?: return null
    if (uri.rawUserInfo != null || !(scheme == "https" || scheme == "http" && host in loopback)) return null
    return "$scheme://$host" + if (uri.port >= 0) ":${uri.port}" else ""
}

private fun uri(text: String) = runCatching { URI(text.trim()) }.getOrNull()

/** Port of the CLI's ParseLink. Null when [raw] isn't a share link this app will talk to. */
fun parseLink(raw: String): Link? {
    val u = uri(raw) ?: return null
    val server = origin(u) ?: return null
    val parts = u.rawPath.orEmpty().trim('/').split('/')
    if (parts.size != 2 || parts[0] != "v" || !parts[1].matches(Regex("[A-Za-z0-9_-]+"))) return null
    return Link(server, parts[1], u.rawFragment.orEmpty())
}

/** A typed server address as an origin; blank is the hosted server. Null when invalid, or plain http off loopback. */
fun normalizeServer(input: String): String? {
    val text = input.trim()
    if (text.isEmpty()) return DEFAULT_SERVER
    val u = uri(if ("://" in text) text else "https://$text") ?: return null
    if (u.rawPath.orEmpty().trim('/').isNotEmpty() || u.rawQuery != null || u.rawFragment != null) return null
    return origin(u)
}

/**
 * Reads a whole stream into one array, after [headroom] free bytes. When [sizeHint] is right that is the only
 * allocation (a growing buffer would hold up to three copies of a big file). Null when the stream holds more than
 * [limit] bytes.
 */
fun InputStream.readSized(sizeHint: Long, limit: Long = Int.MAX_VALUE / 2L, headroom: Int = 0): ByteArray? {
    val end = headroom + limit
    var buffer = ByteArray(headroom + if (sizeHint in 1..limit) sizeHint.toInt() else 32 * 1024)
    var length = headroom
    while (true) {
        if (length < buffer.size) {
            val n = read(buffer, length, buffer.size - length)
            if (n < 0) break
            length += n
        } else {
            val next = read()
            if (next < 0) break
            buffer = buffer.copyOf(maxOf(length * 2L, 32 * 1024L).coerceAtMost(end + 1).toInt())
            buffer[length++] = next.toByte()
        }
        if (length > end) return null
    }
    return if (length == buffer.size) buffer else buffer.copyOf(length)
}

/** The server's HTTP API (protocol/PROTOCOL.md section 5). Calls block: run them off the main thread. */
interface VaultApi {
    fun info(): Info
    /** [views] 0 = no view limit; [ips] comma-separated addresses or CIDR ranges, empty = no lock. */
    fun create(blob: ByteArray, expiry: String, token: String, views: Int = 0, ips: String = ""): Created
    fun meta(id: String): Meta

    /** Downloads the blob. A burn-after-reading secret is destroyed by this call: keep the bytes until decrypted. */
    fun open(id: String): Opened

    /** Already gone (404/410) counts as success. */
    fun delete(id: String, deleteToken: String)

    /** Read receipts keyed by secret id, for the secrets whose delete tokens we hold. Unknown ones are missing. */
    fun stats(deleteTokens: List<String>): Map<String, Stats>
}

class Api(private val server: String) : VaultApi {
    override fun info(): Info = call("GET", "/api/info") { c ->
        val notOurs = IOException("$server is not a Warpvault server")
        if (c.responseCode != 200) throw notOurs
        try {
            val j = c.json()
            if (j.optString("service") != "Warpvault") throw notOurs
            val expiries = j.getJSONArray("allowed_expiries")
            Info(
                j.optString("version"), j.getLong("max_secret_size_mb"), List(expiries.length()) { expiries.getString(it) },
                j.optString("default_expiry"), j.optBoolean("auth_required"), j.optString("client_ip"), j.optInt("max_views"),
            )
        } catch (_: JSONException) {
            throw notOurs
        }
    }

    override fun create(blob: ByteArray, expiry: String, token: String, views: Int, ips: String): Created = call(
        "POST",
        "/api/vault?expiry=" + URLEncoder.encode(expiry, "UTF-8") +
            (if (views > 0) "&views=$views" else "") +
            (if (ips.isNotBlank()) "&ip=" + URLEncoder.encode(ips.trim(), "UTF-8") else ""),
        if (token.isEmpty()) emptyMap() else mapOf("X-Auth-Token" to token), blob,
    ) { c ->
        if (c.responseCode == 401) throw IOException("Wrong or missing upload token")
        if (c.responseCode != 201) throw c.error()
        val j = c.json()
        val burn = j.getBoolean("burn")
        Created(
            j.getString("id"), j.getString("delete_token"), j.getString("created_at"), j.getString("expires_at"), burn,
            j.optInt("max_views", if (burn) 1 else 0), j.optBoolean("ip_locked"),
        )
    }

    override fun meta(id: String): Meta = call("GET", "/api/vault/${segment(id)}") { c ->
        c.requireSecret()
        val j = c.json()
        val burn = j.getBoolean("burn")
        Meta(
            j.getLong("size_bytes"), burn, j.getBoolean("passphrase"), j.getString("expires_at"),
            j.optInt("views_left", if (burn) 1 else 0), j.optBoolean("ip_locked"), j.optBoolean("ip_allowed", true), j.optString("client_ip"),
        )
    }

    override fun open(id: String): Opened = call("POST", "/api/vault/${segment(id)}/open", body = ByteArray(0)) { c ->
        if (c.responseCode == 403) {
            val j = runCatching { c.errorStream?.use { JSONObject(String(it.readBytes())) } }.getOrNull()
            if (j?.optBoolean("ip_locked") == true) throw IpLockedException(j.optString("client_ip"))
        }
        c.requireSecret()
        val blob = c.inputStream.use { it.readSized(c.contentLengthLong) } ?: throw IOException("The server sent too much data")
        // the server says whether this was the last view: someone else may have opened it since the metadata loaded
        Opened(blob, c.getHeaderField("X-Burn-Destroyed") == "true")
    }

    override fun delete(id: String, deleteToken: String) = call("DELETE", "/api/vault/${segment(id)}", mapOf("X-Delete-Token" to deleteToken)) { c ->
        if (c.responseCode !in 200..299 && c.responseCode != 404 && c.responseCode != 410) throw c.error()
    }

    override fun stats(deleteTokens: List<String>): Map<String, Stats> = call(
        "POST", "/api/vault/stats", mapOf("Content-Type" to "application/json"),
        JSONObject().put("tokens", org.json.JSONArray(deleteTokens)).toString().toByteArray(),
    ) { c ->
        if (c.responseCode != 200) throw c.error()
        val j = c.json()
        j.keys().asSequence().associateWith { id ->
            j.getJSONObject(id).let { Stats(it.getInt("views"), it.getInt("max_views"), it.getBoolean("gone")) }
        }
    }

    private fun segment(id: String) = URLEncoder.encode(id, "UTF-8")

    private fun <T> call(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        handle: (HttpURLConnection) -> T,
    ): T {
        val c = URI(server + path).toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 120_000
            c.instanceFollowRedirects = false // a redirect must never carry a token to another host
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "warpvault-android")
            headers.forEach(c::setRequestProperty)
            if (body != null) {
                c.doOutput = true
                if ("Content-Type" !in headers) c.setRequestProperty("Content-Type", "application/octet-stream")
                c.setFixedLengthStreamingMode(body.size)
                // in pieces: handed the whole array at once, the HTTP stack buffers a second copy of it
                c.outputStream.use { body.inputStream().copyTo(it, 64 * 1024) }
            }
            return handle(c)
        } finally {
            c.disconnect()
        }
    }

    private fun HttpURLConnection.json() = JSONObject(inputStream.use { String(it.readBytes()) })

    private fun HttpURLConnection.requireSecret() {
        if (responseCode == 404 || responseCode == 410) throw GoneException(responseCode)
        if (responseCode != 200) throw error()
    }

    /** The server's {"error"} text, else the status. */
    private fun HttpURLConnection.error(): IOException {
        val text = runCatching { errorStream?.use { JSONObject(String(it.readBytes())).getString("error") } }.getOrNull()
        return IOException(text ?: "Server returned HTTP $responseCode")
    }
}
