package su.afk.kemonos.pikpak.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import su.afk.kemonos.pikpak.BuildConfig
import su.afk.kemonos.pikpak.data.PikPakClientConfig
import su.afk.kemonos.pikpak.data.PikPakDns
import su.afk.kemonos.pikpak.data.api.PikPakAuthApi
import su.afk.kemonos.pikpak.data.api.PikPakDriveApi
import su.afk.kemonos.pikpak.data.token.PikPakAuthInterceptor
import su.afk.kemonos.pikpak.data.token.PikPakDeviceId
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object PikPakNetworkModule {

    @Provides
    @Singleton
    @Named("PikPakLogging")
    fun provideLogging(): HttpLoggingInterceptor =
        HttpLoggingInterceptor().apply {
            /** Токены и STS-креды не должны попадать в лог даже в debug. */
            redactHeader("Authorization")
            redactHeader("x-captcha-token")
            redactHeader("x-oss-security-token")
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.HEADERS
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }

    @Provides
    @Singleton
    @PikPakAuthOkHttp
    fun provideAuthClient(
        @Named("PikPakLogging") logging: HttpLoggingInterceptor,
        deviceId: PikPakDeviceId,
        dns: PikPakDns,
    ): OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .addInterceptor { chain ->
            /** Заголовки клиента нужны и без токена: вход тоже их проверяет. */
            val request = chain.request().newBuilder()
                .header("User-Agent", PikPakClientConfig.USER_AGENT)
                .header("x-client-id", PikPakClientConfig.CLIENT_ID)
                .header("x-client-version", PikPakClientConfig.CLIENT_VERSION)
                .header("x-device-id", deviceId.value)
                .header("country", "US")
                .build()
            chain.proceed(request)
        }
        .addInterceptor(logging)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    @PikPakDriveOkHttp
    fun provideDriveClient(
        @Named("PikPakLogging") logging: HttpLoggingInterceptor,
        authInterceptor: PikPakAuthInterceptor,
        dns: PikPakDns,
    ): OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .addInterceptor(authInterceptor)
        .addInterceptor(logging)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Перенос файлов: длинные таймауты и без логирования.
     *
     * `callTimeout` намеренно не выставлен — он ограничивает весь вызов целиком,
     * а видеофайл на медленной сети законно едет дольше любого разумного предела.
     */
    @Provides
    @Singleton
    @PikPakUploadOkHttp
    fun provideUploadClient(dns: PikPakDns): OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .build()

    @Provides
    @Singleton
    @Named("PikPakAuthRetrofit")
    fun provideAuthRetrofit(
        @PikPakAuthOkHttp client: OkHttpClient,
    ): Retrofit = Retrofit.Builder()
        .baseUrl(PikPakClientConfig.AUTH_BASE_URL)
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    @Provides
    @Singleton
    @Named("PikPakDriveRetrofit")
    fun provideDriveRetrofit(
        @PikPakDriveOkHttp client: OkHttpClient,
    ): Retrofit = Retrofit.Builder()
        .baseUrl(PikPakClientConfig.DRIVE_BASE_URL)
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    @Provides
    @Singleton
    fun providePikPakAuthApi(
        @Named("PikPakAuthRetrofit") retrofit: Retrofit,
    ): PikPakAuthApi = retrofit.create(PikPakAuthApi::class.java)

    @Provides
    @Singleton
    fun providePikPakDriveApi(
        @Named("PikPakDriveRetrofit") retrofit: Retrofit,
    ): PikPakDriveApi = retrofit.create(PikPakDriveApi::class.java)
}
