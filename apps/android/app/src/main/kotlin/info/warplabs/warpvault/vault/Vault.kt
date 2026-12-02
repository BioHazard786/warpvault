package info.warplabs.warpvault.vault

import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class Kind { Text, File }

/**
 * The plaintext inside a blob. [name] is the file name for [Kind.File], else empty. The content is [buffer] from
 * [offset] on, so a decrypted file is never copied again just to strip its header.
 */
class Secret(val kind: Kind, val name: String, internal val buffer: ByteArray, internal val offset: Int = 0) {
    val size get() = buffer.size - offset
    fun text() = String(buffer, offset, size)
    fun writeTo(out: OutputStream) = out.write(buffer, offset, size)
    fun copyInto(target: ByteArray, at: Int) = buffer.copyInto(target, at, offset)
}

class VaultException(val code: Code, message: String) : Exception(message) {
    enum class Code { NotBlob, BadKey, PassphraseRequired, Decrypt }
}

/**
 * The Warpvault blob format (protocol/PROTOCOL.md): AES-256-GCM, key = HKDF(link key [|| PBKDF2(passphrase)]).
 * The server only ever sees the blob. Must reproduce protocol/fixtures/vectors.json byte for byte, like the web
 * app (web/src/lib/vault.ts) and the CLI (cli/internal/vault).
 */
object Vault {
    private const val VERSION: Byte = 1
    private const val FLAG_PASS = 1
    private const val SALT_LEN = 16
    private const val NONCE_LEN = 12
    private const val HEADER_LEN = 2 + SALT_LEN + NONCE_LEN // also the GCM additional data
    private const val TAG_LEN = 16
    private const val KEY_LEN = 32
    private const val PBKDF2_ITERATIONS = 600_000
    private const val MAX_NAME_BYTES = 0xffff
    private const val PLAIN_OVERHEAD = 1 + 2 // kind + nameLen

    private val random = SecureRandom()

    private fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)

    /** A fresh link key: 32 random bytes, base64url without padding (43 characters). */
    fun newKey(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(KEY_LEN))

    /** True when the blob header says a passphrase is required. */
    fun needsPassphrase(blob: ByteArray) =
        blob.size >= HEADER_LEN + TAG_LEN && blob[0] == VERSION && blob[1].toInt() and FLAG_PASS != 0

    /** Exact size of the blob [seal] produces, for checking the server's limit before reading or encrypting. */
    fun sealedSize(name: String, dataLength: Long): Long =
        HEADER_LEN + PLAIN_OVERHEAD + name.toByteArray().size + dataLength + TAG_LEN

    /**
     * Free bytes to leave before a file's content in its [Secret.buffer]: [seal] writes the plaintext prefix there
     * instead of copying the file. (Sealing in place doesn't help: Android's cipher then copies the input itself.)
     */
    fun headroom(name: String) = PLAIN_OVERHEAD + name.toByteArray().size

    /** Encrypts [secret]. [salt] and [nonce] are parameters for the test vectors only; never pass them otherwise. */
    fun seal(
        secret: Secret,
        key: String,
        passphrase: String = "",
        salt: ByteArray = randomBytes(SALT_LEN),
        nonce: ByteArray = randomBytes(NONCE_LEN),
    ): ByteArray {
        val name = if (secret.kind == Kind.File) secret.name.toByteArray() else ByteArray(0)
        require(name.size <= MAX_NAME_BYTES) { "File name is too long" }
        val prefix = PLAIN_OVERHEAD + name.size
        val length = prefix + secret.size
        val roomy = secret.offset >= prefix
        val plain = if (roomy) secret.buffer else ByteArray(length).also { secret.copyInto(it, prefix) }
        val at = if (roomy) secret.offset - prefix else 0
        ByteBuffer.wrap(plain, at, prefix).put(if (secret.kind == Kind.File) 1 else 0).putShort(name.size.toShort()).put(name)
        val out = ByteArray(HEADER_LEN + length + TAG_LEN)
        out[0] = VERSION
        out[1] = (if (passphrase.isEmpty()) 0 else FLAG_PASS).toByte()
        salt.copyInto(out, 2)
        nonce.copyInto(out, 2 + SALT_LEN)
        cipher(Cipher.ENCRYPT_MODE, key, passphrase, salt, nonce, out).doFinal(plain, at, length, out, HEADER_LEN)
        return out
    }

    /** Decrypts a blob; throws [VaultException]. */
    fun open(blob: ByteArray, key: String, passphrase: String = ""): Secret {
        if (blob.size < HEADER_LEN + TAG_LEN || blob[0] != VERSION || blob[1].toInt() and FLAG_PASS.inv() != 0)
            throw VaultException(VaultException.Code.NotBlob, "This is not a Warpvault secret (wrong format).")
        val protected = needsPassphrase(blob)
        if (protected && passphrase.isEmpty())
            throw VaultException(VaultException.Code.PassphraseRequired, "This secret needs a passphrase.")
        val salt = blob.copyOfRange(2, 2 + SALT_LEN)
        val nonce = blob.copyOfRange(2 + SALT_LEN, HEADER_LEN)
        val cipher = cipher(Cipher.DECRYPT_MODE, key, if (protected) passphrase else "", salt, nonce, blob)
        val plain = try {
            cipher.doFinal(blob, HEADER_LEN, blob.size - HEADER_LEN)
        } catch (_: AEADBadTagException) {
            throw VaultException(VaultException.Code.Decrypt, "Wrong key or passphrase, or the data was modified.")
        }
        val malformed = VaultException(VaultException.Code.NotBlob, "This secret is malformed.")
        if (plain.size < PLAIN_OVERHEAD) throw malformed
        val nameLength = ByteBuffer.wrap(plain, 1, 2).short.toInt() and 0xffff
        if (plain.size < PLAIN_OVERHEAD + nameLength) throw malformed
        return Secret(
            if (plain[0].toInt() == 1) Kind.File else Kind.Text,
            String(plain, PLAIN_OVERHEAD, nameLength),
            plain,
            PLAIN_OVERHEAD + nameLength,
        )
    }

    /** AES-256-GCM over the derived key, with the blob's first [HEADER_LEN] bytes as additional data. */
    private fun cipher(mode: Int, key: String, passphrase: String, salt: ByteArray, nonce: ByteArray, header: ByteArray): Cipher {
        val k = key.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }?.let { Base64.getUrlDecoder().decode(it) }
            ?: throw VaultException(VaultException.Code.BadKey, "The link's key is malformed. Copy the complete link, including the part after #.")
        val derived = if (passphrase.isEmpty()) hkdf(k, salt, "warpvault/1")
        else hkdf(k + pbkdf2(passphrase, salt), salt, "warpvault/1/pass")
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(derived, "AES"), GCMParameterSpec(TAG_LEN * 8, nonce))
            updateAAD(header, 0, HEADER_LEN)
        }
    }

    private fun pbkdf2(passphrase: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LEN * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded // UTF-8 password
        } finally {
            spec.clearPassword()
        }
    }

    /** HKDF-SHA256 (RFC 5869) for a single 32-byte block, which is all the protocol asks for. */
    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: String): ByteArray {
        fun hmac(key: ByteArray, data: ByteArray) =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
        return hmac(hmac(salt, ikm), info.toByteArray() + 1.toByte())
    }
}
