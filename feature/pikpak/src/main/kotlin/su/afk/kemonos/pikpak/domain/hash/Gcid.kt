package su.afk.kemonos.pikpak.domain.hash

import java.io.InputStream
import java.security.MessageDigest

/**
 * GCID — хэш семейства Xunlei, которым PikPak адресует уже известные ему файлы.
 *
 * Считается в два прохода: SHA-1 каждого блока, затем SHA-1 от конкатенации
 * этих сумм. Размер блока зависит от размера файла, поэтому один и тот же файл
 * обязан дать один и тот же GCID у любого клиента — иначе «мгновенная»
 * загрузка не сработает и файл поедет байтами.
 */
internal object Gcid {

    private const val BASE_BLOCK_SIZE = 0x40000L // 256 KiB
    private const val MAX_BLOCKS = 0x200L        // 512
    private const val READ_BUFFER = 64 * 1024

    /**
     * Размер блока подбирается так, чтобы блоков было не больше [MAX_BLOCKS]:
     * иначе на крупных файлах второй проход считался бы по гигантскому массиву.
     */
    fun blockSize(fileSize: Long): Long {
        var size = BASE_BLOCK_SIZE
        while (fileSize / size > MAX_BLOCKS) {
            size = size shl 1
        }
        return size
    }

    /**
     * @param input читается ровно один раз и последовательно — поток может быть
     *        неперематываемым (content:// из MediaStore).
     */
    fun compute(input: InputStream, fileSize: Long): String {
        val block = blockSize(fileSize)
        val outer = MessageDigest.getInstance("SHA-1")
        val inner = MessageDigest.getInstance("SHA-1")

        val buffer = ByteArray(READ_BUFFER)
        var bytesInBlock = 0L
        var sawAnyByte = false

        while (true) {
            /**
             * Читаем не больше, чем осталось до конца блока: иначе байты
             * следующего блока попали бы в текущий SHA-1.
             */
            val remainingInBlock = block - bytesInBlock
            val toRead = minOf(buffer.size.toLong(), remainingInBlock).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) break

            sawAnyByte = true
            inner.update(buffer, 0, read)
            bytesInBlock += read

            if (bytesInBlock == block) {
                outer.update(inner.digest())
                bytesInBlock = 0L
            }
        }

        /** Хвост короче блока — он тоже полноценный блок. */
        if (bytesInBlock > 0L || !sawAnyByte) {
            outer.update(inner.digest())
        }

        return outer.digest().toHexUpperCase()
    }

    private fun ByteArray.toHexUpperCase(): String =
        joinToString(separator = "") { byte -> "%02X".format(byte) }
}
