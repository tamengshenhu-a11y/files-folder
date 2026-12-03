package su.afk.kemonos.vault.crypto

/**
 * Names of files and folders on Drive: creator names, post titles and file
 * names never reach Google in the clear.
 *
 * Deterministic on purpose (a synthetic IV, as in SIV): the same name in the
 * vault always gives the same Drive name, so "is this creator's folder there
 * already" is one Drive query, not a listing of everything. What that shows
 * Google is only that two items have the same name; the names stay unknown.
 *
 *   iv   = HMAC-SHA256(macKey, name)[0..12]
 *   body = AES-256-GCM(encKey, iv, name, aad = "pvn1")
 *   Drive name = "pv1." + base64url(iv ‖ body)
 *
 * Different names give different IVs (a collision needs 2^48 names), so the
 * GCM nonce is never reused with different text. Reading back checks the tag
 * and that the IV is the one the name gives.
 */
class NameCipher(master: MasterKey) {
    private val macKey = master.derive("pawvault name mac v1")
    private val encKey = master.derive("pawvault name enc v1")

    fun encrypt(name: String): String {
        val plain = name.toByteArray(Charsets.UTF_8)
        val iv = Primitives.hmac(macKey, plain).copyOf(Primitives.NONCE_BYTES)
        val body = Primitives.seal(encKey, iv, plain, AAD)
        return PREFIX + Primitives.toB64Url(iv + body)
    }

    /** null: not one of ours, damaged, or from another vault. */
    fun decrypt(driveName: String): String? {
        if (!driveName.startsWith(PREFIX)) return null
        val raw = Primitives.fromB64Url(driveName.removePrefix(PREFIX)) ?: return null
        if (raw.size < Primitives.NONCE_BYTES + Primitives.TAG_BYTES) return null
        val iv = raw.copyOfRange(0, Primitives.NONCE_BYTES)
        val body = raw.copyOfRange(Primitives.NONCE_BYTES, raw.size)
        val plain = runCatching { Primitives.open(encKey, iv, body, AAD) }.getOrNull() ?: return null
        val expected = Primitives.hmac(macKey, plain).copyOf(Primitives.NONCE_BYTES)
        if (!Primitives.constantTimeEquals(expected, iv)) return null
        return String(plain, Charsets.UTF_8)
    }

    companion object {
        const val PREFIX = "pv1."
        private val AAD = "pvn1".toByteArray(Charsets.US_ASCII)

        fun looksEncrypted(driveName: String): Boolean = driveName.startsWith(PREFIX)
    }
}
