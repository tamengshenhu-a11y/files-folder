package su.afk.kemonos.pikpak.data.oss

import android.util.Base64
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Подпись запросов Aliyun OSS (схема V1, «OSS AccessKeyId:Signature»).
 *
 * Реализовано вручную, а не через SDK Aliyun: нужен ровно один PUT, а SDK
 * тянет за собой заметный объём зависимостей.
 */
internal object OssSignature {

    /** OSS требует именно RFC 1123 в GMT и сверяет расхождение по времени. */
    fun httpDate(now: Date = Date()): String =
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(now)

    /**
     * @param ossHeaders заголовки `x-oss-*`; в подпись они входят отсортированными
     *        по имени в нижнем регистре.
     * @param resource канонический ресурс: `/{bucket}/{key}` в НЕэкранированном виде.
     */
    fun authorization(
        credentials: OssCredentials,
        method: String,
        contentMd5: String,
        contentType: String,
        date: String,
        ossHeaders: Map<String, String>,
        resource: String,
    ): String {
        val canonicalizedHeaders = ossHeaders
            .mapKeys { (name, _) -> name.lowercase(Locale.US) }
            .toSortedMap()
            .entries
            .joinToString(separator = "") { (name, value) -> "$name:$value\n" }

        val stringToSign = buildString {
            append(method).append('\n')
            append(contentMd5).append('\n')
            append(contentType).append('\n')
            append(date).append('\n')
            append(canonicalizedHeaders)
            append(resource)
        }

        val mac = Mac.getInstance(HMAC_SHA1).apply {
            init(SecretKeySpec(credentials.accessKeySecret.toByteArray(Charsets.UTF_8), HMAC_SHA1))
        }
        val signature = Base64.encodeToString(
            mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP,
        )

        return "OSS ${credentials.accessKeyId}:$signature"
    }

    private const val HMAC_SHA1 = "HmacSHA1"
}
