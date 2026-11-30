package su.afk.kemonos.profile.di

import su.afk.kemonos.network.api.SiteRetrofitProvider
import su.afk.kemonos.domain.SelectedSite
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import su.afk.kemonos.profile.BuildConfig
import su.afk.kemonos.profile.data.api.AccountApi
import su.afk.kemonos.profile.data.api.AuthenticationApi
import su.afk.kemonos.profile.data.api.FavoritesApi
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object NetworkModule {

    @Provides
    @Singleton
    fun provideAuthenticationApi(retrofit: Retrofit): AuthenticationApi =
        retrofit.create(AuthenticationApi::class.java)

    @Provides
    @Singleton
    fun provideFavoritesApi(retrofit: Retrofit): FavoritesApi =
        retrofit.create(FavoritesApi::class.java)

    @Provides
    @Singleton
    fun provideAccountApi(retrofit: Retrofit): AccountApi =
        retrofit.create(AccountApi::class.java)

    @Provides
    @Singleton
    @Named("FormAuthLogging")
    fun provideFormAuthLogging(): HttpLoggingInterceptor =
        HttpLoggingInterceptor().apply {
            /** Пароль уходит в теле формы, а сессия возвращается кукой: ни того, ни другого в логе быть не должно. */
            redactHeader("Cookie")
            redactHeader("Set-Cookie")
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BASIC
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }

    @Provides
    @Singleton
    @FormAuthOkHttp
    fun provideFormAuthOkHttp(
        @Named("FormAuthLogging") logging: HttpLoggingInterceptor,
    ): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(logging)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Экземпляры, привязанные к источнику. */
    @Provides
    @Singleton
    fun provideFavoritesApiBySite(
        provider: SiteRetrofitProvider,
    ): Map<SelectedSite, @JvmSuppressWildcards FavoritesApi> =
        provider.createApis(FavoritesApi::class.java)
}