package su.afk.kemonos.pikpak.data.token

import android.content.SharedPreferences
import androidx.core.content.edit
import su.afk.kemonos.pikpak.di.PikPakEncryptedPrefs
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Стабильный идентификатор устройства для запросов PikPak.
 *
 * Берём случайный UUID, а не ANDROID_ID: серверу нужна лишь стабильность в
 * пределах установки, а реальный идентификатор устройства отдавать незачем.
 */
@Singleton
internal class PikPakDeviceId @Inject constructor(
    @param:PikPakEncryptedPrefs private val prefs: SharedPreferences,
) {

    val value: String by lazy { readOrCreate() }

    private fun readOrCreate(): String {
        prefs.getString(KEY, null)?.let { return it }

        val generated = md5Hex(UUID.randomUUID().toString())
        prefs.edit(commit = true) { putString(KEY, generated) }
        return generated
    }

    private fun md5Hex(source: String): String =
        MessageDigest.getInstance("MD5")
            .digest(source.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }

    private companion object {
        const val KEY = "pikpak_device_id"
    }
}
