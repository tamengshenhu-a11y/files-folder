package su.afk.kemonos.vault.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.Primitives
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the vault key on this phone so the passphrase is typed once, and the
 * download queue can encrypt in the background.
 *
 * The master key is stored sealed with an AES key that lives in the Android
 * Keystore (hardware-backed where the phone has it) and cannot be read out of
 * it, so a copy of the app's files is useless on another device.
 */
class LocalKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(vaultId: String, master: MasterKey) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, deviceKey())
        val raw = master.exportForWrapping()
        try {
            cipher.updateAAD(vaultId.toByteArray(Charsets.UTF_8))
            val sealed = cipher.doFinal(raw)
            prefs.edit()
                .putString(KEY_VAULT, vaultId)
                .putString(KEY_IV, Primitives.toB64(cipher.iv))
                .putString(KEY_SEALED, Primitives.toB64(sealed))
                .commit()
        } finally {
            raw.fill(0)
        }
    }

    /** null: nothing kept for [vaultId], or the device key is gone (screen lock removed on some phones). */
    fun load(vaultId: String): MasterKey? {
        if (prefs.getString(KEY_VAULT, null) != vaultId) return null
        val iv = prefs.getString(KEY_IV, null)?.let(Primitives::fromB64) ?: return null
        val sealed = prefs.getString(KEY_SEALED, null)?.let(Primitives::fromB64) ?: return null
        return runCatching {
            val key = existingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(vaultId.toByteArray(Charsets.UTF_8))
            val raw = cipher.doFinal(sealed)
            MasterKey(raw).also { raw.fill(0) }
        }.getOrNull()
    }

    fun clear() {
        prefs.edit().clear().commit()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = (keyStore().getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun deviceKey(): SecretKey = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "pawvault_master_wrap"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFS = "vault_device_key"
        const val KEY_VAULT = "vault"
        const val KEY_IV = "iv"
        const val KEY_SEALED = "sealed"
    }
}
