package su.afk.kemonos.pikpak.data.oss

/**
 * Временные STS-креды на одну загрузку, выданные PikPak.
 *
 * PikPak не принимает байты сам: он выдаёт доступ в свой бакет Aliyun OSS,
 * куда клиент и кладёт файл.
 */
internal data class OssCredentials(
    val accessKeyId: String,
    val accessKeySecret: String,
    val securityToken: String,
    val bucket: String,
    val endpoint: String,
    val key: String,
) {
    /**
     * Хост, куда кладутся байты.
     *
     * Собственный домен OSS уже указывает на конкретный бакет, и добавлять его
     * имя нельзя: `vip-lixian-07.upload-a10b.mypikpak.com` не существует, тогда
     * как `upload-a10b.mypikpak.com` — это он и есть. Имя бакета дописывается
     * только к настоящим адресам регионов Aliyun.
     */
    fun bucketHost(): String {
        val host = endpoint
            .removePrefix("https://")
            .removePrefix("http://")
            .trim('/')

        if (host.startsWith("$bucket.")) return host
        return if (host.endsWith(ALIYUN_SUFFIX)) "$bucket.$host" else host
    }

    private companion object {
        const val ALIYUN_SUFFIX = ".aliyuncs.com"
    }
}
