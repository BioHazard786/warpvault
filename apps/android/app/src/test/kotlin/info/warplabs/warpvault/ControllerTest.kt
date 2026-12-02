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
    override fun info() = Info("test", 1, listOf("burn"), "burn", false)
    override fun create(blob: ByteArray, expiry: String, token: String): Created {
        this.blob = blob
        return Created("abc", "del", "2099-01-01T00:00:00Z", "2099-01-02T00:00:00Z", true)
    }
    override fun meta(id: String) = blob?.let { Meta(it.size.toLong(), true, Vault.needsPassphrase(it), "2099-01-02T00:00:00Z") } ?: throw GoneException(410)
    override fun open(id: String): ByteArray {
        opens++
        return blob?.also { blob = null } ?: throw GoneException(410)
    }
    override fun delete(id: String, deleteToken: String) { blob = null }
}

class ControllerTest {
    private val server = FakeServer()
    private val store = MemoryStore()

    // Unconfined everywhere: every call has finished when it returns
    private fun controller(maxOpen: Long = 1 shl 20) = AppController(
        store, CoroutineScope(Dispatchers.Unconfined), { server }, Dispatchers.Unconfined, Dispatchers.Unconfined, maxOpen,
    )

    private fun AppController.createProtected(): String {
        draft = draft.copy(text = "sk_live", passphrase = "right")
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
    }

    @Test fun neverBurnsASecretTooBigToHold() {
        val c = controller(maxOpen = 10)
        c.openLink(c.createProtected())
        val s = assertNotNull(c.session)
        c.reveal(s)
        assertNotNull(s.error)
        assertEquals(0, server.opens)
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
