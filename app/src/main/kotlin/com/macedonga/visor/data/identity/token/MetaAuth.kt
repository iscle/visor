package com.macedonga.visor.data.identity.token

import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.identity.MetaPost
import com.macedonga.visor.data.identity.pyUrlencode
import com.macedonga.visor.data.identity.text
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

/** The Meta app's own token, so not a user secret. The build reads it from local.properties. */
private fun arAppToken(): String = BuildConfig.META_AR_TOKEN.ifEmpty {
    throw TokenError("This build has no Meta app token. Add VISOR_META_AR_TOKEN to local.properties and build again.")
}

internal const val AR_HOST = "ar.graph.meta.com"

/** Meta turned the FRLA down. */
internal class LoginRefused(message: String) : TokenError(message)

/** The Meta app's user agent, sent on Meta's auth calls. */
private const val META_USER_AGENT =
    "Dalvik/2.1.0 (Linux; U; Android 15) " +
        "[FBAN/Stella;FBAV/289.0.0.25.162;FBSN/Android;FBSV/15;FBLC/en_US]"

/** The glasses' accounts app: the Meta account the Display keeps is minted for this app id and package. */
private const val ACCOUNTS_APP_ID = "1463123261063354"
private const val ACCOUNTS_PACKAGE = "com.meta.smartglass.app.accounts"

/** Meta's auth endpoints, as the Meta app calls them: the logins and the token exchanges. */
@Singleton
class MetaAuth(
    private val transport: MetaPost,
    // The Meta app's token, which a build without it lacks; a test hands its own.
    private val appToken: () -> String,
) {
    @Inject
    constructor(transport: MetaPost) : this(transport, ::arAppToken)

    /** A form POST to one of Meta's auth endpoints, the answer as JSON. */
    suspend fun post(url: String, fields: Map<String, String>, authorization: String? = null): JsonObject {
        val headers = buildMap<String, String> {
            authorization?.let { put("Authorization", it) }
            put("Content-Type", "application/x-www-form-urlencoded")
            put("User-Agent", META_USER_AGENT)
        }
        val reply = try {
            transport.post(url, headers, fields.pyUrlencode().toByteArray(Charsets.US_ASCII))
        } catch (error: Exception) {
            // Refusals come back as replies; only a server never reached lands here.
            throw TokenError("Meta could not be reached: ${error.message}", unreachable = true)
        }
        return try {
            Json.parseToJsonElement(String(reply.body, Charsets.UTF_8)).jsonObject
        } catch (error: Exception) {
            throw TokenError("$url: HTTP ${reply.status}, not JSON")
        }
    }

    /** Trade an FRLA for an AR access token, for the install whose id is [deviceId], as the Meta app keeps its own. */
    suspend fun exchangeFrla(frla: String, deviceId: String): Token {
        val payload = post(
            "https://$AR_HOST/login",
            linkedMapOf(
                "access_token" to appToken(),
                "frl_access_token" to frla,
                "logging_session_id" to UUID.randomUUID().toString(),
                "device_id" to deviceId,
                "format" to "json",
                "generate_session_cookies" to "1",
                "generate_analytics_claim" to "1",
            ),
        )
        payload.errorMessage()?.let { throw LoginRefused("exchange refused: $it") }
        val value = payload.text("access_token")
        if (value.isNullOrEmpty()) {
            throw LoginRefused("no access_token in the response; keys: ${payload.sortedKeys()}")
        }
        return Token(value)
    }

    /**
     * POST /app_token_exchange: an access token for the glasses' accounts app, minted from the user's own Meta login. The
     * user id and the account fields come back with it.
     */
    suspend fun exchangeAccountToken(userToken: Token): AccountIdentity {
        val payload = post(
            "https://$AR_HOST/app_token_exchange",
            linkedMapOf(
                "target_app_id" to ACCOUNTS_APP_ID,
                "package_name" to ACCOUNTS_PACKAGE,
                "extras" to "account_id,is_employee,is_test_user,name,profile_picture_url,analytics_claim",
            ),
            "OAuth ${userToken.value}",
        )
        payload.checkSession()
        payload.errorMessage()?.let { throw TokenError("token exchange refused: $it") }
        val token = payload.text("access_token")
        val userId = payload.text("user_id")
        if (token.isNullOrEmpty() || userId.isNullOrEmpty()) {
            throw TokenError("no access_token or user_id in the answer; keys: ${payload.sortedKeys()}")
        }
        return AccountIdentity(
            accessToken = token,
            userId = userId,
            appId = payload.text("app_id") ?: ACCOUNTS_APP_ID,
            accountId = payload.text("account_id").orEmpty(),
            name = payload.text("name").orEmpty(),
            profilePictureUrl = payload.text("profile_picture_url").orEmpty(),
            isEmployee = (payload["is_employee"] as? JsonPrimitive)?.booleanOrNull == true,
            isTestUser = (payload["is_test_user"] as? JsonPrimitive)?.booleanOrNull == true,
            analyticsClaim = payload.text("analytics_claim").orEmpty(),
        )
    }
}
