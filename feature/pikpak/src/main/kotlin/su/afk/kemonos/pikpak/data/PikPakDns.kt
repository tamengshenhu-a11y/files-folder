package su.afk.kemonos.pikpak.data

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Адреса хостов PikPak, запомненные на время жизни процесса.
 *
 * Системный резолвер ограничивает число запросов от одного приложения и
 * запоминает отказ: пачка параллельных переносов упирается в этот лимит, и
 * дальше живая сеть выглядит как её отсутствие — UnknownHostException при
 * работающем ping. Один успешный ответ на хост снимает вопрос до перезапуска.
 */
@Singleton
internal class PikPakDns @Inject constructor() : Dns {

    private val known = ConcurrentHashMap<String, List<InetAddress>>()

    override fun lookup(hostname: String): List<InetAddress> {
        known[hostname]?.let { return it }

        var last: UnknownHostException? = null

        repeat(ATTEMPTS) { attempt ->
            try {
                return Dns.SYSTEM.lookup(hostname).also { known[hostname] = it }
            } catch (e: UnknownHostException) {
                last = e

                /** Отказ резолвера живёт недолго: пауза дешевле проваленного переноса. */
                if (attempt < ATTEMPTS - 1) Thread.sleep(RETRY_DELAY_MS)
            }
        }

        throw last ?: UnknownHostException(hostname)
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_DELAY_MS = 700L
    }
}
