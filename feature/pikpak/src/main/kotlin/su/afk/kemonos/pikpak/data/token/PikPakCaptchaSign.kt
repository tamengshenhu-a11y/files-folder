package su.afk.kemonos.pikpak.data.token

import su.afk.kemonos.pikpak.data.PikPakClientConfig
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `captcha_sign` = "1." + цепочка md5 по солям клиента.
 *
 * Соли привязаны к версии официального клиента и в этом проекте намеренно
 * пустые (см. [PikPakClientConfig.captchaSalts]). Без них подпись не считается
 * и не отправляется: сервер отвечает `captcha_invalid / no client info found`,
 * и это честнее, чем слать заведомо неверную подпись.
 */
@Singleton
internal class PikPakCaptchaSign @Inject constructor(
    private val deviceId: PikPakDeviceId,
) {

    /** @return null, если соли не заданы. */
    fun of(timestamp: String): String? {
        val salts = PikPakClientConfig.captchaSalts
        if (salts.isEmpty()) return null

        var value = buildString {
            append(PikPakClientConfig.CLIENT_ID)
            append(PikPakClientConfig.CLIENT_VERSION)
            append(PikPakClientConfig.PACKAGE_NAME)
            append(deviceId.value)
            append(timestamp)
        }

        salts.forEach { salt -> value = md5Hex(value + salt) }

        return "1.$value"
    }

    private fun md5Hex(source: String): String =
        MessageDigest.getInstance("MD5")
            .digest(source.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
}
