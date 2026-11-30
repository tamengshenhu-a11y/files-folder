package su.afk.kemonos.pikpak.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import su.afk.kemonos.pikpak.data.PikPakClientConfig
import su.afk.kemonos.pikpak.di.PikPakDataStore
import su.afk.kemonos.pikpak.domain.model.PikPakSettings
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Настройки фичи живут в своём DataStore, а не в общем UiSettingModel:
 * PikPak — отдельный модуль, и остальным экранам эти ключи не нужны.
 */
@Singleton
internal class PikPakSettingsStore @Inject constructor(
    @param:PikPakDataStore private val dataStore: DataStore<Preferences>,
) {

    val settings: Flow<PikPakSettings> = dataStore.data.map { prefs ->
        PikPakSettings(
            enabled = prefs[ENABLED] ?: PikPakSettings.DEFAULT_ENABLED,
            remoteRoot = prefs[REMOTE_ROOT]?.takeIf { it.isNotBlank() }
                ?: PikPakClientConfig.DEFAULT_REMOTE_ROOT,
            keepLocalCopy = prefs[KEEP_LOCAL_COPY] ?: PikPakSettings.DEFAULT_KEEP_LOCAL_COPY,
            wifiOnly = prefs[WIFI_ONLY] ?: PikPakSettings.DEFAULT_WIFI_ONLY,
            groupByCreator = prefs[GROUP_BY_CREATOR] ?: PikPakSettings.DEFAULT_GROUP_BY_CREATOR,
            localOnly = prefs[LOCAL_ONLY] ?: PikPakSettings.DEFAULT_LOCAL_ONLY,
            zipFlat = prefs[ZIP_FLAT] ?: PikPakSettings.DEFAULT_ZIP_FLAT,
        )
    }

    suspend fun current(): PikPakSettings = settings.first()

    suspend fun setEnabled(value: Boolean) = edit { it[ENABLED] = value }

    suspend fun setRemoteRoot(value: String) = edit {
        it[REMOTE_ROOT] = value.trim().trim('/')
            .ifBlank { PikPakClientConfig.DEFAULT_REMOTE_ROOT }
    }

    suspend fun setKeepLocalCopy(value: Boolean) = edit { it[KEEP_LOCAL_COPY] = value }

    suspend fun setWifiOnly(value: Boolean) = edit { it[WIFI_ONLY] = value }

    suspend fun setGroupByCreator(value: Boolean) = edit { it[GROUP_BY_CREATOR] = value }

    suspend fun setLocalOnly(value: Boolean) = edit { it[LOCAL_ONLY] = value }

    suspend fun setZipFlat(value: Boolean) = edit { it[ZIP_FLAT] = value }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        dataStore.edit(block)
    }

    private companion object {
        val ENABLED = booleanPreferencesKey("pikpak_enabled")
        val REMOTE_ROOT = stringPreferencesKey("pikpak_remote_root")
        val KEEP_LOCAL_COPY = booleanPreferencesKey("pikpak_keep_local_copy")
        val WIFI_ONLY = booleanPreferencesKey("pikpak_wifi_only")
        /** Ключ остался от прежней раскладки «автор/пост»: менять — потерять настройку. */
        val GROUP_BY_CREATOR = booleanPreferencesKey("pikpak_folder_per_post")
        val LOCAL_ONLY = booleanPreferencesKey("pikpak_local_only")
        val ZIP_FLAT = booleanPreferencesKey("pikpak_zip_flat")
    }
}
