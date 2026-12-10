package info.warplabs.warpvault

import info.warplabs.warpvault.vault.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.*

private class MemoryStore : Store {
    var history = "[]"
    override suspend fun load() = Settings() to history
    override suspend fun saveSettings(settings: Settings) {}
    override suspend fun saveHistory(json: String) { history = json }
}

/** A one-burn-secret server. */
private class FakeServer : VaultApi {
    var blob: ByteArray? = null
    var opens = 0
    var sentIps = ""
    /** what the server answers to meta: the lock it reports, before anything is opened */
    var allowed = true
    override fun info() = Info("test", 1, listOf("burn"), "burn", false)
    override fun create(blob: ByteArray, expiry: String, token: String, views: Int, ips: String): Created {
        this.blob = blob
        sentIps = ips
        return Created("abc", "del", "2099-01-01T00:00:00Z", "2099-01-02T00:00:00Z", true, ipLocked = ips.isNotEmpty())
    }
    override fun meta(id: String) = blob?.let {
        Meta(it.size.toLong(), true, Vault.needsPassphrase(it), "2099-01-02T00:00:00Z", ipLocked = sentIps.isNotEmpty(), ipAllowed = allowed)
    } ?: throw GoneException(410)
    override fun open(id: String): Opened {
        if (!allowed) throw IpLockedException("198.51.100.4")
        opens++
        return Opened(blob?.also { blob = null } ?: throw GoneException(410), destroyed = true)
    }
    override fun delete(id: String, deleteToken: String) { blob = null }
    override fun stats(deleteTokens: List<String>) = deleteTokens.associate { "abc" to Stats(opens, 1, blob == null) }
}

class ControllerTest {
    private val server = FakeServer()
    private val store = MemoryStore()

    // Unconfined everywhere: every call has finished when it returns
    private fun controller(maxOpen: Long = 1 shl 20) = AppController(
        store, CoroutineScope(Dispatchers.Unconfined), { server }, Dispatchers.Unconfined, Dispatchers.Unconfined, maxOpen,
    )

    private fun AppController.createProtected(): String {
        draft = draft.copy(text = "sk_live", passphrase = "right", passOn = true)
        create()
        assertNull(createError)
        return assertNotNull(result).link
    }

    @Test fun wrongPassphraseKeepsTheOnlyCopyOfABurnedSecret() {
        val c = controller()
        val link = c.createProtected()
        assertEquals(1, parseHistory(store.history).size)
        assertEquals("", c.draft.text)

        c.openLink(link)
        val s = assertNotNull(c.session)
        assertFalse(s.atRisk) // metadata burns nothing
        s.passphrase = "wrong"
        c.reveal(s)
        assertNull(s.secret)
        assertTrue(s.atRisk)

        // another link must not silently replace it
        c.openLink("$DEFAULT_SERVER/v/other#k")
        assertSame(s, c.session)
        assertNotNull(c.pendingLink)
        c.answerPending(false)

        s.passphrase = "right"
        c.reveal(s)
        assertEquals("sk_live", assertNotNull(s.secret).text())
        assertEquals(1, server.opens)
        assertTrue(s.destroyed)
    }

    @Test fun neverBurnsASecretTooBigToHold() {
        val c = controller(maxOpen = 10)
        c.openLink(c.createProtected())
        val s = assertNotNull(c.session)
        c.reveal(s)
        assertNotNull(s.error)
        assertEquals(0, server.opens)
    }

    @Test fun ipLockIsSentAndARefusalUsesNothingUp() {
        val c = controller()
        c.draft = c.draft.copy(ips = "10.0.0.0/8", lockOn = true)
        val link = c.createProtected()
        assertEquals("10.0.0.0/8", server.sentIps)
        assertTrue(c.history.single().ipLocked)

        // the meta answer was "allowed", but the lock refuses at open (say the phone switched networks)
        c.openLink(link)
        val s = assertNotNull(c.session)
        server.allowed = false
        s.passphrase = "right"
        c.reveal(s)
        assertFalse(assertNotNull(s.meta).ipAllowed)
        assertEquals("198.51.100.4", s.meta?.clientIp)
        assertNotNull(server.blob)
        assertEquals(0, server.opens)
    }

    @Test fun switchedOffLocksAreKeptButNotSent() {
        val c = controller()
        c.draft = c.draft.copy(text = "sk_live", ips = "10.0.0.0/8", passphrase = "typed")
        c.create()
        assertEquals("", server.sentIps)
        assertFalse(assertNotNull(c.result).passphrase)
        assertEquals("10.0.0.0/8", c.draft.ips) // still there if the lock is switched back on

        c.openLink(c.result!!.link)
        c.reveal(assertNotNull(c.session)) // no passphrase needed
        assertEquals("sk_live", assertNotNull(c.session?.secret).text())
    }

    @Test fun receiptsFollowTheServer() {
        val c = controller()
        c.openLink(c.createProtected())
        c.refreshStats()
        assertEquals("not opened", info.warplabs.warpvault.ui.receipt(c.history.single(), c.stats))
        val s = assertNotNull(c.session)
        s.passphrase = "right"
        c.reveal(s)
        c.refreshStats()
        assertEquals("burned", info.warplabs.warpvault.ui.receipt(c.history.single(), c.stats))
    }

    @Test fun deletingForgetsTheRecord() {
        val c = controller()
        c.createProtected()
        c.destroy(c.history.single())
        assertNull(server.blob)
        assertTrue(c.history.isEmpty())
        assertTrue(assertNotNull(c.result).destroyed)
    }
}
