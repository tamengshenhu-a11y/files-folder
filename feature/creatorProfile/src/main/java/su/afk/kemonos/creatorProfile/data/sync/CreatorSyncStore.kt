package su.afk.kemonos.creatorProfile.data.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import su.afk.kemonos.creatorProfile.api.CreatorSyncStatus
import su.afk.kemonos.creatorProfile.api.ICreatorSyncStatus
import su.afk.kemonos.creatorProfile.di.CreatorSyncDataStore
import su.afk.kemonos.creatorProfile.domain.sync.CreatorSyncRecord
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Список отслеживаемых авторов в одном ключе DataStore.
 *
 * Таблицы в базе для этого нет намеренно: баз пять — по одной на зеркало, и
 * ради десятка записей пришлось бы завести и мигрировать таблицу в каждой.
 */
@Singleton
internal class CreatorSyncStore @Inject constructor(
    @param:CreatorSyncDataStore private val dataStore: DataStore<Preferences>,
) : ICreatorSyncStatus {

    private val gson = Gson()

    val records = dataStore.data.map { prefs -> decode(prefs[RECORDS]) }

    override val statuses = records.map { list ->
        list.associate { record ->
            ICreatorSyncStatus.keyOf(record.service, record.creatorId) to CreatorSyncStatus(
                service = record.service,
                creatorId = record.creatorId,
                downloadedAtMs = record.uploadedAtMs,
            )
        }
    }

    suspend fun all(): List<CreatorSyncRecord> = records.first()

    /** Запоминает автора после удачной загрузки. Прежняя запись заменяется. */
    suspend fun remember(record: CreatorSyncRecord) {
        dataStore.edit { prefs ->
            val kept = decode(prefs[RECORDS]).filterNot { it.key == record.key }
            prefs[RECORDS] = gson.toJson(kept + record)
        }
    }

    suspend fun forget(key: String) {
        dataStore.edit { prefs ->
            prefs[RECORDS] = gson.toJson(decode(prefs[RECORDS]).filterNot { it.key == key })
        }
    }

    /** Сломанный JSON не должен мешать работе: считаем, что следить пока не за кем. */
    private fun decode(raw: String?): List<CreatorSyncRecord> {
        if (raw.isNullOrBlank()) return emptyList()

        return runCatching {
            gson.fromJson<List<CreatorSyncRecord>>(
                raw,
                object : TypeToken<List<CreatorSyncRecord>>() {}.type,
            )
        }.getOrNull().orEmpty()
    }

    private companion object {
        val RECORDS = stringPreferencesKey("creator_sync_records")
    }
}
