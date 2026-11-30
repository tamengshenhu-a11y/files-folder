package su.afk.kemonos.pawchive.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import su.afk.kemonos.auth.domain.repository.AuthRepository
import su.afk.kemonos.domain.models.AuthUser
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pawchive.PawDestination
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.preferences.UrlPrefs
import javax.inject.Inject

data class PawAccountState(
    val signedIn: Boolean = false,
    val username: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val message: String? = null,
    val siteUrl: String = "",
    val fileHost: String = "",
    val urlSaved: Boolean = false,
)

/**
 * Вход в Pawchive и адрес источника.
 *
 * Сессия пишется в общее хранилище авторизации и переживает перезапуск.
 * Выход стирает её и там, и на сайте.
 */
@HiltViewModel
class PawAccountViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val authSource: PawAuthDataSource,
    private val urlPrefs: UrlPrefs,
    private val navigationManager: NavigationManager,
) : ViewModel() {

    private val _state = MutableStateFlow(PawAccountState())
    val state: StateFlow<PawAccountState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    siteUrl = urlPrefs.siteUrl(PawSite.SITE).value,
                    fileHost = urlPrefs.fileHostOverride(PawSite.SITE).value,
                )
            }
        }

        viewModelScope.launch {
            auth.authState.collect { authState ->
                val site = authState.forSite(PawSite.SITE)
                _state.update { current ->
                    current.copy(
                        signedIn = site.isAuthorized,
                        username = site.user?.username ?: current.username,
                    )
                }
            }
        }
    }

    fun openSettings() {
        navigationManager.navigate(PawDestination.Settings)
    }

    fun onUsername(value: String) = _state.update { it.copy(username = value, message = null) }

    fun onPassword(value: String) = _state.update { it.copy(password = value, message = null) }

    fun onSiteUrl(value: String) = _state.update { it.copy(siteUrl = value, urlSaved = false) }

    fun onFileHost(value: String) = _state.update { it.copy(fileHost = value, urlSaved = false) }

    fun signIn() {
        val current = _state.value
        if (current.username.isBlank() || current.password.isBlank() || current.busy) return

        _state.update { it.copy(busy = true, message = null) }

        viewModelScope.launch {
            when (
                val outcome = authSource.login(
                    site = PawSite.SITE,
                    username = current.username.trim(),
                    password = current.password,
                )
            ) {
                is LoginOutcome.Success -> {
                    auth.saveAuth(
                        site = PawSite.SITE,
                        session = outcome.session,
                        user = AuthUser(
                            id = 0,
                            username = current.username.trim(),
                            createdAt = "",
                            role = "",
                        ),
                    )
                    _state.update { it.copy(busy = false, password = "", message = null) }
                }

                LoginOutcome.Rejected ->
                    _state.update { it.copy(busy = false, message = REJECTED) }

                is LoginOutcome.Failed ->
                    _state.update { it.copy(busy = false, message = outcome.message) }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            val session = auth.authState.first().forSite(PawSite.SITE).session
            if (!session.isNullOrBlank()) authSource.logout(PawSite.SITE, session)
            auth.clearAuth(PawSite.SITE)
            _state.update { it.copy(message = null, password = "") }
        }
    }

    /** Домен Pawchive время от времени меняется. Без этого поля сборку пришлось бы пересобирать. */
    fun saveUrls() {
        val current = _state.value
        viewModelScope.launch {
            urlPrefs.setSiteUrl(PawSite.SITE, current.siteUrl.trim())
            urlPrefs.setFileHostOverride(PawSite.SITE, current.fileHost.trim())
            _state.update {
                it.copy(
                    urlSaved = true,
                    siteUrl = urlPrefs.siteUrl(PawSite.SITE).value,
                    fileHost = urlPrefs.fileHostOverride(PawSite.SITE).value,
                )
            }
        }
    }

    private companion object {
        const val REJECTED = "rejected"
    }
}
