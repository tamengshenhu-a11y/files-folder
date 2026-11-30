package su.afk.kemonos.lite.di

import androidx.navigation3.runtime.NavKey
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.lite.LiteDestination
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.navigation.tab.BottomTab
import su.afk.kemonos.profile.api.domain.IGetProfileDestinationUseCase
import javax.inject.Singleton

/**
 * Навигация облегчённой сборки.
 *
 * Вкладок видно три, но корень обязан быть у каждой записи [BottomTab]:
 * сброс вкладок обходит их все и падает на отсутствующей. Поэтому двум
 * невидимым выдан тот же корень, что и избранному.
 */
@Module
@InstallIn(SingletonComponent::class)
object LiteNavigationModule {

    @Provides
    fun provideInitialTab(): BottomTab = BottomTab.FAVORITES

    @Provides
    fun provideTabRoots(
        profileNavigator: IGetProfileDestinationUseCase,
    ): @JvmSuppressWildcards Map<BottomTab, NavKey> {
        val favorites = profileNavigator.getFavoriteCreatorsDest()

        return mapOf(
            BottomTab.CREATORS to favorites,
            BottomTab.POSTS to favorites,
            BottomTab.FAVORITES to favorites,
            BottomTab.PROFILE to LiteDestination.Account,
        )
    }

    @Provides
    @Singleton
    fun provideNavigationManager(
        roots: @JvmSuppressWildcards Map<BottomTab, NavKey>,
        initialTab: BottomTab,
    ): NavigationManager = NavigationManager(
        roots = roots,
        /**
         * Стартового экрана у облегчённой сборки нет: проверять на запуске
         * нечего, и первый же кадр показывает вкладки.
         */
        mainDest = roots.getValue(BottomTab.FAVORITES),
        initialTab = initialTab,
    )
}
