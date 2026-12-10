package info.warplabs.warpvault

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import info.warplabs.warpvault.vault.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ThemeMode(val label: String) { System("System"), Light("Light"), Dark("Dark"), Amoled("AMOLED") }

/** [server] blank means the hosted one. [token] belongs to [server]: changing the server clears it. */
data class Settings(
    val server: String = "",
    val token: String = "",
    val theme: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = true,
)

interface Store {
    suspend fun load(): Pair<Settings, String>
    suspend fun saveSettings(settings: Settings)
    suspend fun saveHistory(json: String)
}

enum class Tab { Create, Open, Settings }

/** A file chosen to be sent. [read] blocks and fails rather than read more than [limit] bytes. */
interface PickedFile {
    val name: String
    val mime: String

    /** -1 when the provider doesn't say. */
    val size: Long

    /** The content, after [headroom] free bytes. */
    fun read(limit: Long, headroom: Int): ByteArray
}

data class Draft(
    val kind: Kind = Kind.Text,
    val text: String = "",
    val file: PickedFile? = null,
    val expiry: String = "",
    /** view limit within [expiry]; 0 = none. Ignored for burn, which is one view. */
    val views: Int = 0,
    /** comma-separated IPs or CIDR ranges allowed to open it; blank = no lock */
    val ips: String = "",
    val passphrase: String = "",
    /** switched off, the typed [ips] / [passphrase] are kept but not used */
    val lockOn: Boolean = false,
    val passOn: Boolean = false,
)

data class ShareResult(val link: String, val record: HistoryRecord, val passphrase: Boolean, val destroyed: Boolean = false)

/** One link being opened. It lives here, not in a screen, because it can hold the only copy of a burned secret. */
class OpenSession(val link: Link) {
    var meta by mutableStateOf<Meta?>(null)
    var gone by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
    var badKey by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var key by mutableStateOf(link.key)
    var passphrase by mutableStateOf("")

    /** The downloaded ciphertext, kept so a wrong passphrase can be retried without the server. */
    var blob by mutableStateOf<ByteArray?>(null)
    var secret by mutableStateOf<Secret?>(null)

    /** The open took the last view: the server no longer has it. */
    var destroyed by mutableStateOf(false)

    /** Dropping this session would lose a secret the server no longer has (or is deleting right now). */
    val atRisk get() = meta?.burn == true && (busy || blob != null || secret != null)
}

/** All app state. Everything here is touched on the main thread; I/O and crypto hop off it. */
class AppController(
    private val store: Store,
    private val scope: CoroutineScope,
    private val api: (server: String) -> VaultApi = ::Api,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    // opening needs the ciphertext, the plaintext and a copy of it in memory at once
    private val maxOpenBytes: Long = Runtime.getRuntime().maxMemory() / 4,
) {
    var settings by mutableStateOf(Settings())
        private set
    var history by mutableStateOf(emptyList<HistoryRecord>())
        private set
    var info by mutableStateOf<Info?>(null)
        private set
    var infoError by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf(Draft())
    var creating by mutableStateOf(false)
        private set
    var createError by mutableStateOf<String?>(null)
        private set
    var result by mutableStateOf<ShareResult?>(null)
        private set
    var session by mutableStateOf<OpenSession?>(null)
        private set
    var linkError by mutableStateOf<String?>(null)

    /** A link that arrived while the open session [OpenSession.atRisk]; the user decides. */
    var pendingLink by mutableStateOf<Link?>(null)
        private set
    var requestedTab by mutableStateOf<Tab?>(null)

    /** Read receipts by secret id, refreshed each time the history sheet opens. Null until loaded. */
    var stats by mutableStateOf<Map<String, Stats>?>(null)
        private set

    /** Ids being deleted, and why the last delete of an id failed. */
    val deleting = mutableStateMapOf<String, Boolean>()
    val deleteErrors = mutableStateMapOf<String, String>()

    val server get() = settings.server.ifEmpty { DEFAULT_SERVER }

    private var infoJob: Job? = null
    private val loaded = scope.launch {
        val (saved, json) = store.load()
        settings = saved
        history = parseHistory(json)
        refreshInfo()
    }

    // ---- settings ----

    fun saveSettings(new: Settings) {
        val serverChanged = new.server != settings.server
        settings = new
        scope.launch { store.saveSettings(new) }
        if (serverChanged) refreshInfo()
    }

    /** Checks the server before saving it. Returns what is wrong, or null once saved. */
    suspend fun changeServer(input: String): String? {
        val url = normalizeServer(input) ?: return "Enter an https:// address, without a path."
        if (url != DEFAULT_SERVER) try {
            withContext(io) { api(url).info() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return e.message ?: "Couldn't reach that server."
        }
        val stored = if (url == DEFAULT_SERVER) "" else url
        if (stored != settings.server) saveSettings(settings.copy(server = stored, token = ""))
        return null
    }

    fun refreshInfo() {
        infoJob?.cancel()
        info = null
        infoError = null
        val url = server
        infoJob = scope.launch {
            try {
                val got = withContext(io) { api(url).info() }
                info = got
                if (draft.expiry !in got.allowedExpiries) draft = draft.copy(
                    expiry = got.defaultExpiry.takeIf { it in got.allowedExpiries } ?: got.allowedExpiries.firstOrNull() ?: "burn",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                infoError = e.message ?: "Couldn't reach the server."
            }
        }
    }

    // ---- create ----

    fun shareText(text: String) = prefill(draft.copy(kind = Kind.Text, text = text))

    fun shareFile(file: PickedFile) = prefill(draft.copy(kind = Kind.File, file = file))

    private fun prefill(new: Draft) {
        draft = new
        result = null
        createError = null
        requestedTab = Tab.Create
    }

    fun newSecret() { result = null }

    fun create() {
        val info = info ?: return
        if (creating) return
        val d = draft
        val url = server
        val token = if (info.authRequired) settings.token.trim() else ""
        val limit = info.maxSecretSizeMb * 1024 * 1024
        creating = true
        createError = null
        scope.launch {
            try {
                val secret = withContext(io) {
                    if (d.kind == Kind.Text) Secret(Kind.Text, "", d.text.toByteArray())
                    else d.file!!.let {
                        val room = Vault.headroom(it.name)
                        Secret(Kind.File, it.name, it.read(limit, room), room)
                    }
                }
                check(Vault.sealedSize(secret.name, secret.size.toLong()) <= limit) {
                    "Too big: the limit is ${info.maxSecretSizeMb} MB including encryption overhead."
                }
                val key = Vault.newKey()
                val pass = if (d.passOn) d.passphrase else ""
                val blob = withContext(compute) { Vault.seal(secret, key, pass) }
                val views = if (d.expiry == "burn") 0 else d.views
                val made = withContext(io) { api(url).create(blob, d.expiry, token, views, if (d.lockOn) d.ips else "") }
                val link = "$url/v/${made.id}#$key"
                val record = HistoryRecord(made.id, link, made.burn, made.createdAt, made.expiresAt, made.deleteToken, made.maxViews, made.ipLocked)
                result = ShareResult(link, record, pass.isNotEmpty())
                // back to an empty text box: a File draft with no file in it could not be sent
                if (draft == d) draft = Draft(expiry = d.expiry, views = d.views, ips = d.ips, lockOn = d.lockOn)
                loaded.join()
                setHistory((listOf(record) + history.filter { it.id != record.id }).take(MAX_HISTORY))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                createError = e.message ?: "Couldn't create the link."
            } catch (_: OutOfMemoryError) {
                createError = "This phone doesn't have enough memory for a secret that big."
            } finally {
                creating = false
            }
        }
    }

    // ---- history and deletion ----

    private suspend fun setHistory(list: List<HistoryRecord>) {
        history = list
        // history is a convenience: a full disk must not turn a successful create or delete into an error
        runCatching { store.saveHistory(encodeHistory(list)) }
    }

    /** Fetches read receipts for the history, one request per server the links point at. */
    fun refreshStats() {
        val byServer = history.filter { it.deleteToken.isNotEmpty() }.groupBy { parseLink(it.shareUrl)?.server }
        scope.launch {
            val all = mutableMapOf<String, Stats>()
            for ((url, records) in byServer) {
                if (url == null) continue
                // receipts are a nicety: a server that fails (or predates them) just shows none
                runCatching { withContext(io) { api(url).stats(records.map { it.deleteToken }) } }.getOrNull()?.let(all::putAll)
            }
            stats = all
        }
    }

    fun clearHistory() { scope.launch { setHistory(emptyList()) } }

    /** Deletes the secret on the server, then forgets it. */
    fun destroy(record: HistoryRecord) {
        if (deleting[record.id] == true) return
        val url = parseLink(record.shareUrl)?.server ?: return
        deleting[record.id] = true
        deleteErrors.remove(record.id)
        scope.launch {
            try {
                withContext(io) { api(url).delete(record.id, record.deleteToken) }
                result?.takeIf { it.record.id == record.id }?.let { result = it.copy(destroyed = true) }
                setHistory(history.filter { it.id != record.id })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deleteErrors[record.id] = e.message ?: "Couldn't delete it."
            } finally {
                deleting.remove(record.id)
            }
        }
    }

    // ---- open ----

    /** A tapped, scanned or pasted link. Only metadata is fetched: nothing burns until [reveal]. */
    fun openLink(raw: String) {
        requestedTab = Tab.Open
        val link = parseLink(raw)
        if (link == null) {
            linkError = "That isn't a Warpvault link (https://…/v/…#…)."
            return
        }
        linkError = null
        val current = session
        when {
            current?.atRisk != true -> start(link)
            current.link != link -> pendingLink = link
        }
    }

    fun answerPending(discardCurrent: Boolean) {
        val link = pendingLink ?: return
        pendingLink = null
        if (discardCurrent && session?.busy != true) start(link)
    }

    fun closeSession() {
        if (session?.busy != true) session = null
    }

    private fun start(link: Link) {
        val s = OpenSession(link)
        session = s
        loadMeta(s)
    }

    fun loadMeta(s: OpenSession) {
        s.error = null
        scope.launch {
            try {
                s.meta = withContext(io) { api(s.link.server).meta(s.link.id) }
            } catch (e: GoneException) {
                s.gone = e.status
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.error = e.message ?: "Couldn't reach the server."
            }
        }
    }

    fun reveal(s: OpenSession) {
        val meta = s.meta ?: return
        if (s.busy) return
        // checked before the download, which would burn a secret this phone then couldn't hold
        if (meta.sizeBytes > maxOpenBytes) {
            s.error = "Too big to open on this phone. Open the link on a computer; nothing was deleted."
            return
        }
        s.busy = true
        s.error = null
        s.badKey = false
        val key = s.key.trim()
        val passphrase = s.passphrase
        scope.launch {
            try {
                val blob = s.blob ?: withContext(io) { api(s.link.server).open(s.link.id) }.let {
                    s.destroyed = it.destroyed
                    it.blob.also { b -> s.blob = b }
                }
                s.secret = withContext(compute) { Vault.open(blob, key, passphrase) }
                s.blob = null
            } catch (e: GoneException) {
                s.gone = e.status
            } catch (e: IpLockedException) {
                s.meta = meta.copy(ipAllowed = false, clientIp = e.clientIp)
            } catch (e: VaultException) {
                // with a passphrase set, a failed decrypt is the passphrase: don't drag the link's key into it
                s.badKey = e.code == VaultException.Code.BadKey || e.code == VaultException.Code.Decrypt && !meta.passphrase
                s.error = e.message + if (meta.burn) " You can try again: the secret is held on this phone until you close it." else ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.error = e.message ?: "Couldn't open it."
            } catch (_: OutOfMemoryError) {
                s.error = "This phone ran out of memory opening it."
            } finally {
                s.busy = false
            }
        }
    }
}
