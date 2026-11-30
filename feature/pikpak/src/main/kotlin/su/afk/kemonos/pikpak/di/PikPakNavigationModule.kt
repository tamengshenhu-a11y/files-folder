package su.afk.kemonos.pikpak.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.pikpak.api.IPikPakNavigator
import su.afk.kemonos.pikpak.navigation.PikPakNavigator
import su.afk.kemonos.pikpak.presenter.PikPakNavigatorRegister
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
interface PikPakNavigationModule {

    @Binds
    @Singleton
    fun bindPikPakNavigator(impl: PikPakNavigator): IPikPakNavigator

    @Binds
    @IntoSet
    fun bindPikPakNavRegister(impl: PikPakNavigatorRegister): NavRegistrar
}
