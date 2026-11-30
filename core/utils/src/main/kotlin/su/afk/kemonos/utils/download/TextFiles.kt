package su.afk.kemonos.utils.download

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/**
 * Чтение приложенных к посту текстовых файлов.
 *
 * Кодировка в них не объявлена. Японские авторы выкладывают Shift_JIS не реже,
 * чем UTF-8, а прочитанный как UTF-8 Shift_JIS даёт не ошибку, а мусор — и
 * пароль, вытащенный из такого текста, не подходит ни к чему.
 */
object TextFiles {

    /** Порядок важен: UTF-8 проверяется строго, и только потом идут японские. */
    private val FALLBACKS = listOf("windows-31j", "Shift_JIS", "EUC-JP")

    private const val MAX_BYTES = 1 shl 20

    fun read(file: File): String? = runCatching {
        if (file.length() > MAX_BYTES) return@runCatching null
        decode(file.readBytes())
    }.getOrNull()

    /**
     * @return текст, либо null, если он не читается ни одной из кодировок.
     */
    fun decode(bytes: ByteArray): String {
        val body = bytes.withoutBom()

        strictDecoder(Charsets.UTF_8.name())?.let { decoder ->
            runCatching { return decoder.decode(ByteBuffer.wrap(body)).toString() }
        }

        FALLBACKS.forEach { name ->
            strictDecoder(name)?.let { decoder ->
                runCatching { return decoder.decode(ByteBuffer.wrap(body)).toString() }
            }
        }

        /** Ни одна не подошла целиком — берём UTF-8 с заменами, лишь бы что-то. */
        return body.decodeToString()
    }

    /** Строгий: на первом же неверном байте отказывается, а не подставляет «?». */
    private fun strictDecoder(charsetName: String): CharsetDecoder? = runCatching {
        charset(charsetName).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
    }.getOrNull()

    private fun ByteArray.withoutBom(): ByteArray {
        val utf8Bom = size >= 3 &&
            this[0] == 0xEF.toByte() && this[1] == 0xBB.toByte() && this[2] == 0xBF.toByte()

        return if (utf8Bom) copyOfRange(3, size) else this
    }
}
