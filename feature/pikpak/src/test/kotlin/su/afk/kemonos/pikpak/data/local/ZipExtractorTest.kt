package su.afk.kemonos.pikpak.data.local

import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import su.afk.kemonos.utils.DefaultDispatcherProvider

/**
 * Распаковка настоящего защищённого архива.
 *
 * Проверять на живом устройстве дорого и медленно, а поломка здесь тихая:
 * архив просто уезжает в облако запакованным, и по итогу не отличить «пароль
 * не тот» от «распаковка вообще не работает».
 */
class ZipExtractorTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** Тест гоняет всё на одном потоке: подменять диспетчер здесь нечем и незачем. */
    private val extractor = ZipExtractor(DefaultDispatcherProvider)

    @Test
    fun `opens an aes archive with the password from the post body`() = runBlocking {
        val archive = encryptedArchive("secret123", EncryptionMethod.AES)
        val postBody = "<p>お待たせしました</p><p>パスワード：secret123<br />どうぞ</p>"

        val result = extractor.extract(archive, temp.newFolder("out-aes"), listOf(postBody))

        assertTrue("expected Success, got $result", result is ZipExtractResult.Success)
        assertEquals(2, (result as ZipExtractResult.Success).files.size)
    }

    @Test
    fun `opens a zipcrypto archive with the password from the post body`() = runBlocking {
        val archive = encryptedArchive("secret123", EncryptionMethod.ZIP_STANDARD)
        val postBody = "<div>解凍パス<br>secret123<br>よろしく</div>"

        val result = extractor.extract(archive, temp.newFolder("out-std"), listOf(postBody))

        assertTrue("expected Success, got $result", result is ZipExtractResult.Success)
    }

    /** Пустая запись рядом с настоящей: на ней подбор пароля ничего не проверяет. */
    @Test
    fun `is not fooled by an empty entry`() = runBlocking {
        val archive = encryptedArchive("secret123", EncryptionMethod.AES, withEmptyEntry = true)
        val postBody = "wrongone\nパスワード：secret123"

        val result = extractor.extract(archive, temp.newFolder("out-empty"), listOf(postBody))

        assertTrue("expected Success, got $result", result is ZipExtractResult.Success)
    }

    @Test
    fun `reports how many candidates were tried when none fit`() = runBlocking {
        val archive = encryptedArchive("theRealOne", EncryptionMethod.AES)

        val result = extractor.extract(
            archive,
            temp.newFolder("out-miss"),
            listOf("パスワード：notThisOne"),
        )

        assertTrue("expected PasswordNotFound, got $result", result is ZipExtractResult.PasswordNotFound)
        assertTrue((result as ZipExtractResult.PasswordNotFound).candidates > 0)
    }

    @Test
    fun `unencrypted archive needs no password at all`() = runBlocking {
        val archive = temp.newFile("plain.zip")
        archive.delete()

        ZipFile(archive).use { zip ->
            zip.addFile(fileNamed("a.jpg", "one"), ZipParameters())
        }

        val result = extractor.extract(archive, temp.newFolder("out-plain"), emptyList())

        assertTrue("expected Success, got $result", result is ZipExtractResult.Success)
    }

    private fun encryptedArchive(
        password: String,
        method: EncryptionMethod,
        withEmptyEntry: Boolean = false,
    ): File {
        val archive = temp.newFile("locked-${method.name}-$withEmptyEntry.zip")

        /** zip4j создаёт архив сам; пустой файл ему только мешает. */
        archive.delete()

        val params = ZipParameters().apply {
            isEncryptFiles = true
            encryptionMethod = method
            if (method == EncryptionMethod.AES) aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
        }

        ZipFile(archive, password.toCharArray()).use { zip ->
            if (withEmptyEntry) zip.addFile(fileNamed("empty.txt", ""), params)
            zip.addFile(fileNamed("first.jpg", "first payload"), params)
            zip.addFile(fileNamed("second.jpg", "second payload"), params)
        }

        return archive
    }

    private fun fileNamed(name: String, content: String): File =
        temp.newFile("src-${name.hashCode()}-$name").apply { writeText(content) }
}
