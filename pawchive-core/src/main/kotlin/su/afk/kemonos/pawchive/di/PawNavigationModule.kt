package su.afk.kemonos.pawchive.di

import androidx.navigation3.runtime.NavKey
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.download.navigation.DownloadDestination
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.navigation.tab.BottomTab
import su.afk.kemonos.pawchive.PawDestination
import javax.inject.Singleton

/**
 * Навигация сборки Pawchive.
 *
 * Видны три вкладки, но корень обязан быть у каждой записи [BottomTab]:
 * сброс вкладок обходит их все и падает на отсутствующей. Поэтому двум
 * невидимым выдан тот же корень, что и списку авторов.
 */
@Module
@InstallIn(SingletonComponent::class)
object PawNavigationModule {

    @Provides
    fun provideInitialTab(): BottomTab = BottomTab.FAVORITES

    @Provides
    fun provideTabRoots(): @JvmSuppressWildcards Map<BottomTab, NavKey> {
        val creators = PawDestination.Creators

        return mapOf(
            BottomTab.CREATORS to creators,
            BottomTab.POSTS to DownloadDestination.Downloads,
            BottomTab.FAVORITES to creators,
            BottomTab.PROFILE to PawDestination.Account,
        )
    }

    @Provides
    @Singleton
    fun provideNavigationManager(
        roots: @JvmSuppressWildcards Map<BottomTab, NavKey>,
        initialTab: BottomTab,
    ): NavigationManager = NavigationManager(
        roots = roots,
        mainDest = roots.getValue(BottomTab.FAVORITES),
        initialTab = initialTab,
    )
}
