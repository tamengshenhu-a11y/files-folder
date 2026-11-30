package su.afk.kemonos.pawchive.drive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Что делать со ссылкой, которая открывается только после входа, если для автора ничего не решено. */
@Serializable
enum class DriveAccountMode {
    /** Спросить в приложении: какую учётную запись взять (по умолчанию). */
    ASK,

    /** Не спрашивать: учётная запись по умолчанию, а нет доступа — остальные по очереди. */
    AUTO,

    /** Такие ссылки пропускать. */
    NEVER,
}

/**
 * Решение для одного автора.
 *
 * @param account учётная запись, через которую качать; null — ссылки этого автора, требующие входа, не качать.
 */
@Serializable
data class DriveCreatorRule(
    val account: String?,
    val creatorName: String,
)

@Serializable
data class DriveAccountSettings(
    /** Учётные записи Google, добавленные в приложение, в порядке добавления. */
    val accounts: List<String> = emptyList(),
    val defaultAccount: String? = null,
    val mode: DriveAccountMode = DriveAccountMode.ASK,
    /** Ключ — [creatorKey]. */
    val rules: Map<String, DriveCreatorRule> = emptyMap(),
) {
    /** По умолчанию — первой, остальные следом. */
    fun accountsInOrder(): List<String> =
        listOfNotNull(defaultAccount?.takeIf { it in accounts }) + accounts.filter { it != defaultAccount }
}

/** Как поступить со ссылкой, которой нужна учётная запись. */
sealed interface DriveDecision {
    /** Попробовать эти учётные записи по порядку. [remember] — запомнить первую, у которой есть доступ. */
    data class Use(val accounts: List<String>, val remember: Boolean) : DriveDecision

    /** Спросить человека. */
    data object Ask : DriveDecision

    /** Не качать. */
    data object Skip : DriveDecision
}

fun creatorKey(service: String, creatorId: String): String = "$service:$creatorId"

/**
 * Правило автора важнее общего: что раз решили для него, то и делаем, не
 * спрашивая. Учётная запись из правила, которую с тех пор убрали из
 * приложения, — уже не решение: спросить снова.
 */
fun decide(settings: DriveAccountSettings, creatorKey: String): DriveDecision {
    settings.rules[creatorKey]?.let { rule ->
        val account = rule.account ?: return DriveDecision.Skip
        if (account in settings.accounts) return DriveDecision.Use(listOf(account), remember = false)
    }
    return when (settings.mode) {
        DriveAccountMode.NEVER -> DriveDecision.Skip
        DriveAccountMode.ASK -> DriveDecision.Ask
        DriveAccountMode.AUTO -> {
            val order = settings.accountsInOrder()
            if (order.isEmpty()) DriveDecision.Ask else DriveDecision.Use(order, remember = true)
        }
    }
}

/** Токен учётной записи для Drive API. */
sealed interface DriveToken {
    data class Ready(val value: String) : DriveToken

    /** Учётную запись нужно подтвердить на экране (согласие Google): в фоне этого не сделать. */
    data object NeedsConfirm : DriveToken

    /** Такой учётной записи на устройстве нет (её убрали из настроек телефона): пробовать следующую. */
    data object NotOnDevice : DriveToken

    /** Вход Google здесь не работает: нет сервисов Google или приложение не зарегистрировано. */
    data class Unavailable(val why: String) : DriveToken
}

/**
 * Токены учётных записей Google — без экрана.
 *
 * Реализует приложение ([su.afk.kemonos.pawchive.drive] — только интерфейс):
 * окно согласия Google показывает оно, а здесь — то, что можно сделать в фоне.
 * Не привязан — ссылки, требующие входа, ждут решения, а качаются только публичные.
 */
interface DriveTokenSource {
    suspend fun token(account: String): DriveToken

    /** Токен, на который сервер ответил 401: следующий [token] должен дать новый. */
    suspend fun invalidate(token: String)
}

/**
 * Учётные записи и решения по авторам — в prefs, одним JSON.
 *
 * Сами токены здесь не хранятся: их держат сервисы Google, приложение
 * просит токен каждый раз ([DriveTokenSource]).
 */
@Singleton
class DriveAccountStore @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<DriveAccountSettings> = _settings.asStateFlow()

    fun current(): DriveAccountSettings = _settings.value

    @Synchronized
    fun update(change: (DriveAccountSettings) -> DriveAccountSettings) {
        val next = change(_settings.value).normalized()
        prefs.edit().putString(KEY, json.encodeToString(DriveAccountSettings.serializer(), next)).commit()
        _settings.value = next
    }

    fun addAccount(email: String) = update { s ->
        if (email in s.accounts) s else s.copy(
            accounts = s.accounts + email,
            defaultAccount = s.defaultAccount ?: email,
        )
    }

    /** Убрать учётную запись: её правила авторов тоже, иначе по ним молча ничего бы не качалось. */
    fun removeAccount(email: String) = update { s ->
        s.copy(
            accounts = s.accounts - email,
            defaultAccount = s.defaultAccount.takeIf { it != email },
            rules = s.rules.filterValues { it.account != email },
        )
    }

    fun setDefault(email: String) = update { s -> if (email in s.accounts) s.copy(defaultAccount = email) else s }

    fun setMode(mode: DriveAccountMode) = update { it.copy(mode = mode) }

    fun setRule(key: String, rule: DriveCreatorRule) = update { it.copy(rules = it.rules + (key to rule)) }

    fun removeRule(key: String) = update { it.copy(rules = it.rules - key) }

    private fun read(): DriveAccountSettings =
        prefs.getString(KEY, null)
            ?.let { runCatching { json.decodeFromString(DriveAccountSettings.serializer(), it) }.getOrNull() }
            ?.normalized()
            ?: DriveAccountSettings()

    private fun DriveAccountSettings.normalized(): DriveAccountSettings {
        val unique = accounts.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        return copy(
            accounts = unique,
            defaultAccount = defaultAccount?.takeIf { it in unique } ?: unique.firstOrNull(),
        )
    }

    private companion object {
        const val PREFS = "paw_drive_accounts"
        const val KEY = "settings"
    }
}

/**
 * Экран учётных записей Google самого приложения: вопрос по ждущим ссылкам и настройки.
 *
 * Не привязан — такого экрана в сборке нет, и пункта в настройках тоже.
 */
interface PawDriveAccountsScreen {
    /** @param prompt сразу спросить про ждущие ссылки. */
    fun intent(context: Context, prompt: Boolean): android.content.Intent
}
