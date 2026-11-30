package su.afk.kemonos.pikpak.data.dto.auth

import com.google.gson.annotations.SerializedName

internal data class SignInRequestDto(
    @SerializedName("client_id") val clientId: String,
    /** null — веб-клиент секрет не передаёт: Gson просто не положит поле. */
    @SerializedName("client_secret") val clientSecret: String?,
    @SerializedName("username") val username: String,
    @SerializedName("password") val password: String,
)

internal data class RefreshTokenRequestDto(
    @SerializedName("client_id") val clientId: String,
    @SerializedName("client_secret") val clientSecret: String?,
    @SerializedName("grant_type") val grantType: String = "refresh_token",
    @SerializedName("refresh_token") val refreshToken: String,
)

internal data class TokenResponseDto(
    @SerializedName("access_token") val accessToken: String? = null,
    @SerializedName("refresh_token") val refreshToken: String? = null,
    @SerializedName("token_type") val tokenType: String? = null,
    /** Секунды. */
    @SerializedName("expires_in") val expiresIn: Long? = null,
    /** Идентификатор пользователя. */
    @SerializedName("sub") val sub: String? = null,
)

internal data class CaptchaInitRequestDto(
    @SerializedName("client_id") val clientId: String,
    @SerializedName("action") val action: String,
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("captcha_token") val captchaToken: String,
    @SerializedName("meta") val meta: Map<String, String>,
    @SerializedName("redirect_uri") val redirectUri: String,
)

internal data class CaptchaInitResponseDto(
    @SerializedName("captcha_token") val captchaToken: String? = null,
    @SerializedName("expires_in") val expiresIn: Long? = null,
    /** Непустой url = требуется интерактивная проверка, автоматически не пройти. */
    @SerializedName("url") val url: String? = null,
)

internal data class PikPakUserDto(
    @SerializedName("sub") val sub: String? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("email") val email: String? = null,
    @SerializedName("picture") val picture: String? = null,
)

/** Единый формат ошибок обоих хостов PikPak. */
internal data class PikPakErrorDto(
    @SerializedName("error") val error: String? = null,
    @SerializedName("error_code") val errorCode: Int? = null,
    @SerializedName("error_description") val errorDescription: String? = null,
)
