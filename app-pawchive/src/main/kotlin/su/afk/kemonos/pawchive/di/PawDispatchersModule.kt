package su.afk.kemonos.pawchive.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.utils.DefaultDispatcherProvider
import su.afk.kemonos.utils.DispatcherProvider
import javax.inject.Singleton

/** Та же привязка, что и в основном приложении: модули берут диспетчеры отсюда. */
@Module
@InstallIn(SingletonComponent::class)
object PawDispatchersModule {

    @Provides
    @Singleton
    fun provideDispatcherProvider(): DispatcherProvider = DefaultDispatcherProvider
}
