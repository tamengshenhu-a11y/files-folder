package su.afk.kemonos.pikpak.domain.model

import su.afk.kemonos.pikpak.data.PikPakClientConfig

data class PikPakSettings(
    /** Фича включена: без этого кнопка переноса не показывается. */
    val enabled: Boolean = DEFAULT_ENABLED,

    /** Корневая папка внутри диска PikPak. */
    val remoteRoot: String = PikPakClientConfig.DEFAULT_REMOTE_ROOT,

    /**
     * Оставлять скачанный файл в общих «Загрузках».
     *
     * false = файл живёт только в кэше приложения и удаляется сразу после
     * успешной отдачи в PikPak.
     */
    val keepLocalCopy: Boolean = DEFAULT_KEEP_LOCAL_COPY,

    /** Переносить только по Wi-Fi. */
    val wifiOnly: Boolean = DEFAULT_WIFI_ONLY,

    /** Раскладывать файлы по «сайт/автор» вместо общей кучи в корне. */
    val groupByCreator: Boolean = DEFAULT_GROUP_BY_CREATOR,

    /**
     * Оставлять загрузку на устройстве и не отдавать её в PikPak.
     *
     * По умолчанию выключено: обычное скачивание тоже уходит в облако, иначе
     * файл окажется только на телефоне. Включённый флаг — осознанный отказ
     * от выгрузки, а не режим «сначала локально».
     */
    val localOnly: Boolean = DEFAULT_LOCAL_ONLY,

    /**
     * Раскладка распакованных архивов.
     *
     * Спрашивается перед массовой загрузкой, но хранится как настройка:
     * ответ почти всегда один и тот же.
     */
    val zipFlat: Boolean = DEFAULT_ZIP_FLAT,
) {
    companion object {
        const val DEFAULT_ENABLED = false
        /** После выгрузки файл живёт в облаке: вторая копия на телефоне — отдельный выбор. */
        const val DEFAULT_KEEP_LOCAL_COPY = false
        const val DEFAULT_WIFI_ONLY = true
        const val DEFAULT_GROUP_BY_CREATOR = true
        const val DEFAULT_LOCAL_ONLY = false
        const val DEFAULT_ZIP_FLAT = true
    }
}
