package su.afk.kemonos.pikpak.data

/**
 * Всё, что известно про протокол PikPak, собрано здесь.
 *
 * ВАЖНО: публичного API у PikPak нет. Значения ниже описывают веб-клиента
 * сервиса; они не задокументированы и могут перестать работать после
 * обновления сервиса. Поэтому весь «магический» протокол живёт в одном файле,
 * а не размазан по слою данных.
 *
 * [CLIENT_ID], [CLIENT_VERSION], [PACKAGE_NAME] и [captchaSalts] — единый
 * набор: подпись `captcha_sign` считается по первым трём, и сервер проверяет
 * её вместе с ними. Менять что-то одно нельзя, только весь набор целиком.
 */
internal object PikPakClientConfig {

    const val AUTH_BASE_URL = "https://user.mypikpak.com/"
    const val DRIVE_BASE_URL = "https://api-drive.mypikpak.com/"

    const val CLIENT_ID = "YUMx5nI8ZU8Ap8pm"

    /** Веб-клиент секрет не передаёт: пустое значение просто не уходит в запрос. */
    const val CLIENT_SECRET = ""

    const val PACKAGE_NAME = "mypikpak.com"
    const val CLIENT_VERSION = "2.0.0"

    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:129.0) Gecko/20100101 Firefox/129.0"

    /** Диск проверяет источник запроса. */
    const val REFERER = "https://mypikpak.com/"

    /** Действие, для которого запрашивается captcha при входе по паролю. */
    const val CAPTCHA_ACTION_SIGN_IN = "POST:/v1/auth/signin"

    const val REDIRECT_URI = "xlaccsdk01://xbase.cloud/callback?state=harbor"

    /**
     * Соли для `captcha_sign` в порядке применения.
     *
     * Набор привязан к [CLIENT_VERSION]: при обновлении версии клиента соли
     * меняются, и запросы начинают отклоняться с `captcha_invalid`. Значения
     * взяты из открытой реализации rclone (backend/pikpak, лицензия MIT).
     */
    val captchaSalts: List<String> = listOf(
        "C9qPpZLN8ucRTaTiUMWYS9cQvWOE",
        "+r6CQVxjzJV6LCV",
        "F",
        "pFJRC",
        "9WXYIDGrwTCz2OiVlgZa90qpECPD6olt",
        "/750aCr4lm/Sly/c",
        "RB+DT/gZCrbV",
        "",
        "CyLsf7hdkIRxRm215hl",
        "7xHvLi2tOYP0Y92b",
        "ZGTXXxu8E/MIWaEDB+Sm/",
        "1UI3",
        "E7fP5Pfijd+7K+t6Tg/NhuLq0eEUVChpJSkrKxpO",
        "ihtqpG6FMt65+Xk+tWUH2",
        "NhXXU9rg4XXdzo7u5o",
    )

    /** Корневая папка по умолчанию внутри диска PikPak. */
    const val DEFAULT_REMOTE_ROOT = "Kemonos"

    /** Идентификатор корня диска в терминах API. */
    const val ROOT_PARENT_ID = ""
}
