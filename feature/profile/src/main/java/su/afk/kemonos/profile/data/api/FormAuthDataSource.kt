package su.afk.kemonos.profile.data.api

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.preferences.GetRootUrlUseCase
import su.afk.kemonos.profile.di.FormAuthOkHttp
import su.afk.kemonos.profile.utils.extractSessionCookie
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider
import kotlinx.coroutines.withContext

/** Что вернула HTML-форма аккаунта. */
internal sealed interface FormAuthResponse {

    /**
     * @param session кука сессии; у регистрации её может не быть — сайт не
     *                обязан logon'ить сразу после создания аккаунта.
     * @param userId  id аккаунта из сессии, если сервер его туда положил.
     *                Форма не отдаёт профиль, а `/api/v1/account` у таких
     *                источников нет — большего об аккаунте узнать неоткуда.
     */
    data class Success(
        val session: String?,
        val userId: Int?,
    ) : FormAuthResponse

    /** Форма отклонила данные: сервер вернул нас на ту же страницу. */
    data class Rejected(
        val message: String?,
        val url: String,
    ) : FormAuthResponse

    /** Ответ не похож ни на успех, ни на отказ: разметка страницы изменилась. */
    data class Unexpected(
        val code: Int,
        val url: String,
        val body: String?,
    ) : FormAuthResponse
}

/**
 * Вход и регистрация через обычные HTML-формы сайта.
 *
 * У pawchive нет REST-эндпоинтов аутентификации: страницы `/account/login` и
 * `/account/register` принимают form-urlencoded и отвечают редиректом. Успех от
 * отказа отличается адресом в `Location` — при неверных данных сервер
 * возвращает на ту же форму.
 *
 * Сессия приходит обычной кукой `session`, то есть ровно тем, что уже умеет
 * хранить auth-слой и подставлять [su.afk.kemonos.network.auth.AuthCookieInterceptor].
 */
@Singleton
internal class FormAuthDataSource @Inject constructor(
    @param:FormAuthOkHttp private val client: OkHttpClient,
    private val getRootUrlUseCase: GetRootUrlUseCase,
    private val dispatchers: DispatcherProvider,
) {

    suspend fun login(
        site: SelectedSite,
        username: String,
        password: String,
    ): FormAuthResponse = submit(
        site = site,
        path = LOGIN_PATH,
        form = FormBody.Builder()
            .add("username", username)
            .add("password", password)
            /** Куда сайт отправит после успеха. Значение берём из самой формы. */
            .add("location", REDIRECT_LOCATION)
            .build(),
        /** Успех входа без куки бессмысленен: хранить будет нечего. */
        sessionRequired = true,
    )

    suspend fun register(
        site: SelectedSite,
        username: String,
        password: String,
    ): FormAuthResponse = submit(
        site = site,
        path = REGISTER_PATH,
        form = FormBody.Builder()
            .add("username", username)
            .add("password", password)
            .add("confirm_password", password)
            .add("location", REDIRECT_LOCATION)
            .build(),
        sessionRequired = false,
    )

    /**
     * Выход на стороне сайта. Страница отвечает редиректом; отдельного статуса
     * «разлогинен» у неё нет, поэтому успехом считаем сам факт ответа 2xx/3xx.
     */
    suspend fun logout(site: SelectedSite, session: String): Boolean = withContext(dispatchers.io) {
        val request = Request.Builder()
            .url("${getRootUrlUseCase(site)}$LOGOUT_PATH")
            .header("Cookie", "session=$session")
            .get()
            .build()

        runCatching {
            client.newCall(request).execute().use { it.isSuccessful || it.isRedirect }
        }.getOrDefault(false)
    }

    private suspend fun submit(
        site: SelectedSite,
        path: String,
        form: FormBody,
        sessionRequired: Boolean,
    ): FormAuthResponse = withContext(dispatchers.io) {
        val url = "${getRootUrlUseCase(site)}$path"

        val request = Request.Builder()
            .url(url)
            .post(form)
            .build()

        client.newCall(request).execute().use { response ->
            val session = extractSessionCookie(response.headers)

            /**
             * Кука выставляется в обоих случаях: при отказе она несёт только
             * flash-сообщение. Поэтому решает адрес редиректа, а не наличие куки.
             */
            val returnedToForm = response.header("Location").orEmpty()
                .substringBefore('?')
                .trimEnd('/')
                .endsWith(path)

            val accepted = response.isRedirect &&
                !returnedToForm &&
                (!sessionRequired || !session.isNullOrBlank())

            when {
                accepted -> FormAuthResponse.Success(
                    session = session,
                    userId = sessionPayload(session)?.let(::userIdOf),
                )

                response.isRedirect && returnedToForm -> FormAuthResponse.Rejected(
                    message = sessionPayload(session)?.let(::flashMessageOf),
                    url = url,
                )

                else -> FormAuthResponse.Unexpected(
                    code = response.code,
                    url = url,
                    body = runCatching { response.peekBody(BODY_PEEK_BYTES).string() }.getOrNull(),
                )
            }
        }
    }

    /**
     * Полезная часть сессионной куки Flask.
     *
     * Кука имеет вид `<base64 payload>.<timestamp>.<signature>`; подпись нам не
     * нужна, а payload — обычный JSON. Сжатый вариант (кука начинается с точки)
     * не разбираем: ради id аккаунта и текста ошибки тянуть zlib незачем.
     */
    private fun sessionPayload(session: String?): String? {
        if (session.isNullOrBlank() || session.startsWith(".")) return null

        return runCatching {
            String(
                android.util.Base64.decode(
                    session.substringBefore('.'),
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING,
                ),
                Charsets.UTF_8,
            )
        }.getOrNull()
    }

    /** `{"_flashes":[{" t":["message","Username or password is incorrect"]}]}` */
    private fun flashMessageOf(payload: String): String? =
        FLASH_MESSAGE.find(payload)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /** Flask-Login кладёт id пользователя строкой: `{"_user_id":"42"}`. */
    private fun userIdOf(payload: String): Int? =
        USER_ID.find(payload)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private companion object {
        const val LOGIN_PATH = "/account/login"
        const val LOGOUT_PATH = "/account/logout"
        const val REGISTER_PATH = "/account/register"

        /** Значение скрытого поля `location` в формах. */
        const val REDIRECT_LOCATION = "/artists"

        const val BODY_PEEK_BYTES = 4096L

        val FLASH_MESSAGE = Regex(""""message"\s*,\s*"([^"]*)"""")
        val USER_ID = Regex(""""_user_id"\s*:\s*"?(\d+)"?""")
    }
}
