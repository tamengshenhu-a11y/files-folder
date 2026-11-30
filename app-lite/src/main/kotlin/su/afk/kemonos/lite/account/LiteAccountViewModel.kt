package su.afk.kemonos.lite.account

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
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.AuthUser
import su.afk.kemonos.lite.LiteSite
import su.afk.kemonos.preferences.UrlPrefs
import javax.inject.Inject

data class LiteAccountState(
    val signedIn: Boolean = false,
    val username: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val message: String? = null,

    /** Адрес источника: меняется, когда у сайта меняется домен. */
    val siteUrl: String = "",
    val fileHost: String = "",
    val urlSaved: Boolean = false,
)

/**
 * Вход и адрес источника — всё, что этой сборке нужно от «настроек».
 *
 * Экран профиля основного приложения сюда не взят намеренно: он ведёт в
 * облако и в полные настройки, а здесь нет ни того, ни другого.
 */
@HiltViewModel
class LiteAccountViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val authSource: LiteAuthDataSource,
    private val urlPrefs: UrlPrefs,
) : ViewModel() {

    private val _state = MutableStateFlow(LiteAccountState())
    val state: StateFlow<LiteAccountState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    siteUrl = urlPrefs.siteUrl(LiteSite.SITE).value,
                    fileHost = urlPrefs.fileHostOverride(LiteSite.SITE).value,
                )
            }
        }

        viewModelScope.launch {
            auth.authState.collect { authState ->
                val site = authState.forSite(LiteSite.SITE)

                _state.update { current ->
                    current.copy(
                        signedIn = site.isAuthorized,
                        username = site.user?.username ?: current.username,
                    )
                }
            }
        }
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
            val outcome = authSource.login(
                site = LiteSite.SITE,
                username = current.username.trim(),
                password = current.password,
            )

            when (outcome) {
                is LoginOutcome.Success -> {
                    auth.saveAuth(
                        site = LiteSite.SITE,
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
                    _state.update { it.copy(busy = false, message = "Wrong username or password") }

                is LoginOutcome.Failed ->
                    _state.update { it.copy(busy = false, message = outcome.message) }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            val session = auth.authState.first().forSite(LiteSite.SITE).session
            if (!session.isNullOrBlank()) authSource.logout(LiteSite.SITE, session)

            auth.clearAuth(LiteSite.SITE)
            _state.update { it.copy(message = null) }
        }
    }

    /**
     * Сохраняет адреса.
     *
     * Домен источника время от времени меняется, и без этого экрана сборку
     * пришлось бы пересобирать на каждый такой переезд.
     */
    fun saveUrls() {
        val current = _state.value

        viewModelScope.launch {
            urlPrefs.setSiteUrl(LiteSite.SITE, current.siteUrl.trim())
            urlPrefs.setFileHostOverride(LiteSite.SITE, current.fileHost.trim())

            _state.update {
                it.copy(
                    urlSaved = true,
                    siteUrl = urlPrefs.siteUrl(LiteSite.SITE).value,
                    fileHost = urlPrefs.fileHostOverride(LiteSite.SITE).value,
                )
            }
        }
    }
}
