package su.afk.kemonos.vault.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The few primitives the vault is built on, all from the platform (javax.crypto):
 * AES-256-GCM, HMAC-SHA256 and HKDF over it. Nothing home-made beyond how
 * they are put together, so the same code runs on the phone and in the JVM tests.
 */
internal object Primitives {

    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16
    private const val TAG_BITS = TAG_BYTES * 8

    val random: SecureRandom by lazy { SecureRandom() }

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** RFC 5869 with SHA-256. [salt] null = a block of zeros, as the RFC says. */
    fun hkdf(ikm: ByteArray, salt: ByteArray?, info: String, length: Int = KEY_BYTES): ByteArray {
        val prk = hmac(salt ?: ByteArray(32), ikm)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var counter = 1
        while (written < length) {
            previous = hmac(prk, previous, info.toByteArray(Charsets.UTF_8), byteArrayOf(counter.toByte()))
            val take = minOf(previous.size, length - written)
            System.arraycopy(previous, 0, out, written, take)
            written += take
            counter++
        }
        return out
    }

    fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray? = null): Cipher {
        require(nonce.size == NONCE_BYTES) { "nonce" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (aad != null) cipher.updateAAD(aad)
        return cipher
    }

    fun seal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray? = null): ByteArray =
        gcm(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain)

    /** Throws [javax.crypto.AEADBadTagException] when the bytes or the key are wrong. */
    fun open(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray? = null): ByteArray =
        gcm(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed)

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    private val b64url = Base64.getUrlEncoder().withoutPadding()
    private val b64urlDecoder = Base64.getUrlDecoder()
    private val b64 = Base64.getEncoder()
    private val b64Decoder = Base64.getDecoder()

    fun toB64Url(bytes: ByteArray): String = b64url.encodeToString(bytes)
    fun fromB64Url(text: String): ByteArray? = runCatching { b64urlDecoder.decode(text) }.getOrNull()
    fun toB64(bytes: ByteArray): String = b64.encodeToString(bytes)
    fun fromB64(text: String): ByteArray? = runCatching { b64Decoder.decode(text) }.getOrNull()
}

/**
 * The vault's one secret: 32 random bytes made when the vault is created.
 *
 * Every other key is derived from it, so changing the passphrase only wraps
 * this again ([PassphraseWrap]); nothing on Drive has to be encrypted anew.
 */
class MasterKey(bytes: ByteArray) {
    private val key: ByteArray = bytes.copyOf()

    init {
        require(key.size == Primitives.KEY_BYTES) { "master key must be 32 bytes" }
    }

    internal fun derive(info: String, salt: ByteArray? = null): ByteArray = Primitives.hkdf(key, salt, info)

    /** For wrapping it (with the passphrase or the device key) only. */
    internal fun exportForWrapping(): ByteArray = key.copyOf()

    /** Wipes the copy held here; the object is useless afterwards. */
    fun destroy() = key.fill(0)

    companion object {
        fun generate(): MasterKey = MasterKey(Primitives.randomBytes(Primitives.KEY_BYTES))
    }
}
