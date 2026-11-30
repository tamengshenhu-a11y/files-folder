@file:Suppress("DEPRECATION")

package su.afk.kemonos.pikpak.di

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Named
import javax.inject.Singleton

private const val SECURE_PREFS_NAME = "pikpak_secure_prefs"

@Module
@InstallIn(SingletonComponent::class)
internal object PikPakStorageModule {

    @Provides
    @Singleton
    @PikPakDataStore
    fun providePikPakDataStore(
        @ApplicationContext context: Context,
        @Named("AppScope") appScope: CoroutineScope,
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            scope = appScope,
            produceFile = { context.preferencesDataStoreFile("pikpak_prefs") },
        )

    /**
     * Токены PikPak — секрет, поэтому лежат зашифрованными, как и сессии сайтов.
     *
     * Файл может не расшифроваться после переноса бэкапом на другое устройство:
     * тогда его проще пересоздать, чем оставлять приложение неработоспособным —
     * пользователь просто войдёт заново.
     */
    @Provides
    @Singleton
    @PikPakEncryptedPrefs
    fun providePikPakEncryptedPrefs(
        @ApplicationContext context: Context,
    ): SharedPreferences {
        /**
         * Ключ создаётся здесь, а не берётся из графа: `MasterKey` уже
         * предоставляет модуль авторизации сайтов, и второй такой же биндинг
         * сломал бы сборку компонента дублем.
         */
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return try {
            createEncryptedPrefs(context, masterKey)
        } catch (e: Exception) {
            context.deleteSharedPreferences(SECURE_PREFS_NAME)
            createEncryptedPrefs(context, masterKey)
        }
    }

    private fun createEncryptedPrefs(
        context: Context,
        masterKey: MasterKey,
    ): SharedPreferences =
        EncryptedSharedPreferences.create(
            context,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
}
