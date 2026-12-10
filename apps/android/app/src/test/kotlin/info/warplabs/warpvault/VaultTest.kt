package info.warplabs.warpvault

import info.warplabs.warpvault.vault.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import kotlin.test.*

private fun Secret.bytes() = ByteArrayOutputStream().also(::writeTo).toByteArray()

private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** The shared protocol vectors: the web app and the CLI must reproduce the same bytes. */
class VaultTest {
    private val vectors = JSONObject(File("../../../protocol/fixtures/vectors.json").readText()).getJSONArray("vectors")
        .let { list -> List(list.length()) { list.getJSONObject(it) } }

    private fun failure(blob: ByteArray, key: String, passphrase: String) =
        assertFailsWith<VaultException> { Vault.open(blob, key, passphrase) }.code

    @Test fun reproducesEveryVector() {
        assertTrue(vectors.isNotEmpty())
        for (v in vectors) {
            val name = v.getString("name")
            val key = v.getString("kBase64url")
            val passphrase = if (v.isNull("passphrase")) "" else v.getString("passphrase")
            val secret = Secret(if (v.getInt("kind") == 1) Kind.File else Kind.Text, v.getString("filename"), hex(v.getString("data")))
            val blob = hex(v.getString("blob"))

            assertContentEquals(blob, Vault.seal(secret, key, passphrase, hex(v.getString("salt")), hex(v.getString("nonce"))), name)
            // a file read with headroom is sealed from its own buffer: same bytes, content untouched
            val room = Vault.headroom(secret.name)
            val roomy = Secret(secret.kind, secret.name, ByteArray(room) + secret.bytes(), room)
            assertContentEquals(blob, Vault.seal(roomy, key, passphrase, hex(v.getString("salt")), hex(v.getString("nonce"))), name)
            assertContentEquals(secret.bytes(), roomy.bytes(), name)
            assertEquals(blob.size.toLong(), Vault.sealedSize(secret.name, secret.size.toLong()), name)
            assertEquals(passphrase.isNotEmpty(), Vault.needsPassphrase(blob), name)
            val opened = Vault.open(blob, key, passphrase)
            assertEquals(secret.kind, opened.kind, name)
            assertEquals(secret.name, opened.name, name)
            assertContentEquals(secret.bytes(), opened.bytes(), name)
        }
    }

    @Test fun rejectsTamperingAndWrongSecrets() {
        val v = vectors.first { !it.isNull("passphrase") }
        val key = v.getString("kBase64url")
        val passphrase = v.getString("passphrase")
        val blob = hex(v.getString("blob"))
        for (i in listOf(2, 18, 30, blob.size - 1)) { // salt, nonce, ciphertext, tag
            val bad = blob.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertEquals(VaultException.Code.Decrypt, failure(bad, key, passphrase), "byte $i")
        }
        assertEquals(VaultException.Code.NotBlob, failure(blob.copyOf().also { it[0] = 2 }, key, passphrase))
        assertEquals(VaultException.Code.NotBlob, failure(blob.copyOf(20), key, passphrase))
        assertEquals(VaultException.Code.Decrypt, failure(blob, key, "$passphrase!"))
        assertEquals(VaultException.Code.PassphraseRequired, failure(blob, key, ""))
        assertEquals(VaultException.Code.BadKey, failure(blob, key.dropLast(1), passphrase))
    }

    @Test fun freshKeysAndNonces() {
        val key = Vault.newKey()
        assertEquals(43, key.length)
        val secret = Secret(Kind.Text, "", "hello".toByteArray())
        assertFalse(Vault.seal(secret, key).contentEquals(Vault.seal(secret, key)))
    }
}

class LinkTest {
    @Test fun parses() {
        assertEquals(Link("https://vault.example.com", "a8X2mP9z", "KEY"), parseLink(" https://vault.example.com/v/a8X2mP9z#KEY "))
        assertEquals(Link("http://127.0.0.1:8080", "abc", ""), parseLink("http://127.0.0.1:8080/v/abc"))
        for (bad in listOf(
            "", "abc", "https://x.com/d/abc#k", "https://x.com/v/#k", "https://x.com/v/a/b#k",
            "http://vault.example.com/v/abc#k", "https://user@x.com/v/abc#k", "file:///v/abc",
        )) assertNull(parseLink(bad), bad)
    }

    @Test fun normalizesServers() {
        assertEquals(DEFAULT_SERVER, normalizeServer("  "))
        assertEquals("https://vault.example.com", normalizeServer("Vault.Example.com/"))
        assertEquals("http://localhost:8080", normalizeServer("http://localhost:8080"))
        assertNull(normalizeServer("http://vault.example.com"))
        assertNull(normalizeServer("https://example.com/vault"))
    }
}

class ReadSizedTest {
    private fun read(length: Int, hint: Long, limit: Long = 1 shl 20) =
        ByteArray(length) { it.toByte() }.inputStream().readSized(hint, limit)

    @Test fun readsWhateverTheHintSays() {
        for (length in listOf(0, 1, 10, 32 * 1024, 100_000)) for (hint in listOf(-1L, 0L, 5L, length.toLong(), 200_000L))
            assertContentEquals(ByteArray(length) { it.toByte() }, read(length, hint), "length $length, hint $hint")
    }

    @Test fun leavesHeadroom() {
        for (hint in listOf(-1L, 5L, 100_000L)) {
            val read = assertNotNull(ByteArray(100_000) { 7 }.inputStream().readSized(hint, 100_000, headroom = 20))
            assertEquals(100_020, read.size)
            assertContentEquals(ByteArray(100_000) { 7 }, read.copyOfRange(20, read.size))
        }
        assertNull(ByteArray(11).inputStream().readSized(11, 10, headroom = 20))
    }

    @Test fun refusesMoreThanTheLimit() {
        assertNull(read(11, 11, limit = 10))
        assertNull(read(11, 5, limit = 10))
        assertNull(read(100_000, -1, limit = 50_000))
        assertEquals(10, read(10, 10, limit = 10)?.size)
    }
}

class HistoryTest {
    @Test fun roundTripsAndDropsExpired() {
        val live = HistoryRecord("a", "https://x/v/a#k", true, "2026-01-01T00:00:00Z", "2026-01-02T10:00:00.123456789+05:30", "t")
        val old = live.copy(id = "b", expiresAt = "2025-12-31T00:00:00Z")
        val now = Instant.parse("2026-01-01T00:00:00Z")
        assertEquals(listOf(live), parseHistory(encodeHistory(listOf(live, old)), now))
        assertEquals(emptyList(), parseHistory("not json", now))
        assertEquals(emptyList(), parseHistory("""[1,{"id":""}]""", now))
    }

    @Test fun viewLimitsAndLocksRoundTripAndOldRecordsGetDefaults() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val rec = HistoryRecord("a", "https://x/v/a#k", true, "2026-01-01T00:00:00Z", "2099-01-01T00:00:00Z", "t", maxViews = 3, ipLocked = true)
        assertEquals(listOf(rec), parseHistory(encodeHistory(listOf(rec)), now))
        val old = parseHistory("""[{"id":"b","shareUrl":"https://x/v/b#k","burn":true,"expiresAt":"2099-01-01T00:00:00Z"}]""", now).single()
        assertEquals(1, old.maxViews)
        assertFalse(old.ipLocked)
    }
}
