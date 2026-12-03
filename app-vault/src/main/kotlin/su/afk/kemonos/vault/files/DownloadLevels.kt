package su.afk.kemonos.vault.files

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.pawchive.levels.PawLevel
import su.afk.kemonos.pawchive.levels.PawLevelNames
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The download menu's levels by the names every other menu uses ([Level]):
 * its favourites list is the 作者 level, a creator's post list the 投稿 level.
 * Binding this turns the levels on there.
 */
@Singleton
class DownloadLevelNames @Inject constructor() : PawLevelNames {
    override fun name(level: PawLevel): String = when (level) {
        PawLevel.CREATOR -> Level.CREATOR.label
        PawLevel.POST -> Level.POST.label
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DownloadLevelsModule {
    @Binds
    abstract fun bindLevelNames(impl: DownloadLevelNames): PawLevelNames
}
