package su.afk.kemonos.pikpak.data.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import su.afk.kemonos.pikpak.data.dto.auth.CaptchaInitRequestDto
import su.afk.kemonos.pikpak.data.dto.auth.CaptchaInitResponseDto
import su.afk.kemonos.pikpak.data.dto.auth.PikPakUserDto
import su.afk.kemonos.pikpak.data.dto.auth.RefreshTokenRequestDto
import su.afk.kemonos.pikpak.data.dto.auth.SignInRequestDto
import su.afk.kemonos.pikpak.data.dto.auth.TokenResponseDto

/** user.mypikpak.com — вход и обновление токена. */
internal interface PikPakAuthApi {

    /**
     * @param authorization токен уже вошедшего клиента.
     *
     * Без него сервер не связывает запрос с аккаунтом и отвечает
     * `captcha_invalid / no client info found`. При входе по паролю токена
     * ещё нет — тогда null.
     */
    @POST("v1/shield/captcha/init")
    suspend fun captchaInit(
        @Header("Authorization") authorization: String?,
        @Body body: CaptchaInitRequestDto,
    ): Response<CaptchaInitResponseDto>

    @POST("v1/auth/signin")
    suspend fun signIn(
        @Header("x-captcha-token") captchaToken: String?,
        @Body body: SignInRequestDto,
    ): Response<TokenResponseDto>

    /** Обновление живёт отдельно от интерцептора, иначе получится рекурсия. */
    @POST("v1/auth/token")
    suspend fun refreshToken(
        @Body body: RefreshTokenRequestDto,
    ): Response<TokenResponseDto>

    @GET("v1/user/me")
    suspend fun me(
        @Header("Authorization") authorization: String,
    ): Response<PikPakUserDto>
}
