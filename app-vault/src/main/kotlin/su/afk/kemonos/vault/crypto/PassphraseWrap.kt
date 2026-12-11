package su.afk.kemonos.vault.crypto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.crypto.AEADBadTagException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The vault key file ("vault.key" in the vault folder on Drive): the master
 * key, sealed with a key made from the passphrase.
 *
 * It is the only way back into the vault on a new phone or after the app is
 * reinstalled, and useless without the passphrase. The passphrase itself is
 * never stored or sent anywhere.
 */
@Serializable
data class WrappedKey(
    val format: Int = 1,
    /** Ties the key to its vault: every file's Drive entry carries the same id. */
    val vaultId: String,
    val kdf: String = KDF,
    val iterations: Int,
    val salt: String,
    val nonce: String,
    val sealed: String,
    val created: Long = 0,
) {
    companion object {
        const val KDF = "PBKDF2WithHmacSHA256"
    }
}

object PassphraseWrap {
    /** OWASP's figure for PBKDF2-HMAC-SHA256 (2023): about a second on a phone, once per new install. */
    const val ITERATIONS = 600_000
    private const val MIN_ITERATIONS = 1_000
    private const val MAX_ITERATIONS = 10_000_000
    const val MIN_LENGTH = 8

    private val json = Json { ignoreUnknownKeys = true }

    fun wrap(master: MasterKey, passphrase: CharArray, vaultId: String, iterations: Int = ITERATIONS, now: Long = System.currentTimeMillis()): WrappedKey {
        val salt = Primitives.randomBytes(16)
        val nonce = Primitives.randomBytes(Primitives.NONCE_BYTES)
        val kek = derive(passphrase, salt, iterations)
        val raw = master.exportForWrapping()
        try {
            val sealed = Primitives.seal(kek, nonce, raw, aad(vaultId))
            return WrappedKey(
                vaultId = vaultId,
                iterations = iterations,
                salt = Primitives.toB64(salt),
                nonce = Primitives.toB64(nonce),
                sealed = Primitives.toB64(sealed),
                created = now,
            )
        } finally {
            raw.fill(0)
            kek.fill(0)
        }
    }

    /** null: wrong passphrase (or a damaged file). */
    fun unwrap(wrapped: WrappedKey, passphrase: CharArray): MasterKey? {
        if (wrapped.kdf != WrappedKey.KDF) return null
        val salt = Primitives.fromB64(wrapped.salt) ?: return null
        val nonce = Primitives.fromB64(wrapped.nonce) ?: return null
        val sealed = Primitives.fromB64(wrapped.sealed) ?: return null
        /** A damaged or foreign key file: no endless key derivation, and "wrong passphrase" rather than a crash. */
        if (wrapped.iterations !in MIN_ITERATIONS..MAX_ITERATIONS || salt.isEmpty()) return null
        val kek = derive(passphrase, salt, wrapped.iterations)
        return try {
            val raw = Primitives.open(kek, nonce, sealed, aad(wrapped.vaultId))
            MasterKey(raw).also { raw.fill(0) }
        } catch (_: AEADBadTagException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            kek.fill(0)
        }
    }

    fun encode(wrapped: WrappedKey): ByteArray = json.encodeToString(WrappedKey.serializer(), wrapped).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): WrappedKey? = runCatching {
        json.decodeFromString(WrappedKey.serializer(), String(bytes, Charsets.UTF_8))
    }.getOrNull()

    private fun derive(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, Primitives.KEY_BYTES * 8)
        return try {
            SecretKeyFactory.getInstance(WrappedKey.KDF).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun aad(vaultId: String) = "pawvault key v1:$vaultId".toByteArray(Charsets.UTF_8)

    /** Rules shown when the passphrase is chosen. null = fine. */
    fun problemWith(passphrase: String): String? = when {
        passphrase.length < MIN_LENGTH -> "${MIN_LENGTH} 文字以上にしてください"
        passphrase.isBlank() -> "空白だけのパスフレーズは使えません"
        else -> null
    }
}

/**
 * The vault's index and small local records, sealed with the master key so
 * that even the app's own storage holds no plain names.
 */
object LocalSeal {
    fun seal(master: MasterKey, purpose: String, plain: ByteArray): ByteArray {
        val key = master.derive("pawvault local $purpose v1")
        val nonce = Primitives.randomBytes(Primitives.NONCE_BYTES)
        return nonce + Primitives.seal(key, nonce, plain)
    }

    fun open(master: MasterKey, purpose: String, sealed: ByteArray): ByteArray? {
        if (sealed.size < Primitives.NONCE_BYTES + Primitives.TAG_BYTES) return null
        val key = master.derive("pawvault local $purpose v1")
        return runCatching {
            Primitives.open(key, sealed.copyOfRange(0, Primitives.NONCE_BYTES), sealed.copyOfRange(Primitives.NONCE_BYTES, sealed.size))
        }.getOrNull()
    }
}
