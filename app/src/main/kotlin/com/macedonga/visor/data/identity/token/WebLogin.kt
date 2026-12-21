package com.macedonga.visor.data.identity.token

import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.identity.pyUrlencode
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.domain.model.account.AuthorizeRequest
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// One Meta login flow: these four values only work together.
private const val APP_ID = "934401142814369"
private const val META_REDIRECT_URI = "https://accounts.meta.com/native/oidc/redirect/metaai"
private const val AUTHORIZE_URL = "https://accounts.meta.com/oidc/"
private const val EXCHANGE_URL = "https://api.accounts.meta.com/native/oidc/token-exchange/"

private val random = SecureRandom()

/** [bytes] random bytes, base64url, no padding. */
private fun tokenUrlsafe(bytes: Int): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

/** Browser login to FRLA to ARAe, with the FRLA cached between runs. */
class WebLoginSource(
    private val cacheFile: File,
    private val sealer: KeystoreSealer,
    private val auth: MetaAuth,
    /** This install's id, the one every /login sends. */
    private val deviceId: () -> String,
) {

    /** True when an FRLA is cached. Says nothing about whether Meta still accepts it. */
    val hasCachedLogin: Boolean get() = loggedIn ?: (readCache() != null).also { loggedIn = it }

    @Volatile private var loggedIn: Boolean? = null

    // One token for the run: each exchange opens a new Meta session, and Meta ends the older ones, with the
    // requests still in flight on them.
    private val token = AtomicReference<Token?>(null)

    // One exchange at a time; who asks meanwhile waits for its token without holding a thread.
    private val exchanging = Mutex()

    suspend fun get(): Token {
        token.get()?.let { return it }
        exchanging.withLock {
            token.get()?.let { return it }
            val cached = readCache() ?: throw TokenError("not logged in to Meta")
            try {
                return auth.exchangeFrla(cached, deviceId()).also(token::set)
            } catch (error: TokenError) {
                // Only an FRLA Meta turned down means log in again.
                if (error is LoginRefused) throw TokenError("the saved Meta login no longer works (${error.message}); log in again")
                throw error
            }
        }
    }

    /** Meta no longer takes [dropped]: the next [get] exchanges the login for a new token. */
    fun forget(dropped: Token) {
        token.compareAndSet(dropped, null)
    }

    fun begin(): AuthorizeRequest {
        val state = tokenUrlsafe(16)
        val query = linkedMapOf(
            "app_id" to APP_ID,
            "scope" to "openid",
            "response_type" to "code",
            "redirect_uri" to META_REDIRECT_URI,
            "state" to state,
        ).pyUrlencode()
        return AuthorizeRequest("$AUTHORIZE_URL?$query")
    }

    /** The native login was handed a code: exchange it and cache the FRLA. */
    suspend fun finishCode(code: String) {
        writeCache(exchangeCode(code))
    }

    /** The native login was handed the FRLA itself. */
    fun finishToken(frla: String) {
        writeCache(frla)
    }

    /** The cached FRLA, or null when not logged in or unreadable. */
    fun cachedToken(): String? = readCache()

    /** Forget the cached login. */
    fun logOut() {
        token.set(null)
        cacheFile.delete()
        loggedIn = false
    }

    /** The auth code for an FRLA. Returns the token; throws [TokenError] otherwise. */
    private suspend fun exchangeCode(code: String): String {
        val payload = auth.post(EXCHANGE_URL, linkedMapOf("mt_app_id" to APP_ID, "oidc_auth_code" to code, "redirect_uri" to META_REDIRECT_URI))
        val token = payload.text("access_token").orEmpty()
        val userId = payload.text("user_id").orEmpty()
        // The Meta app's own guard: it refuses the response unless both are present.
        if (token.isEmpty() || userId.isEmpty()) {
            // A refusal comes as a problem document: title, status, detail. Say what it said.
            val problem = listOf("title", "status", "detail").mapNotNull { key -> payload.text(key)?.let { "$key=$it" } }
            throw TokenError(
                if (problem.isNotEmpty()) "token-exchange refused the code: ${problem.joinToString(", ")}"
                else "token-exchange returned no access_token/user_id pair; keys: ${payload.sortedKeys()}",
            )
        }
        return token
    }

    private fun readCache(): String? {
        if (!cacheFile.exists()) return null
        return try {
            String(sealer.unseal(cacheFile.readBytes()), Charsets.UTF_8).trim().ifEmpty { null }
        } catch (error: Exception) {
            // A cache sealed by another install is not an error worth failing on: log in
            // again and overwrite it.
            null
        }
    }

    private fun writeCache(frla: String) {
        token.set(null)
        cacheFile.parentFile?.mkdirs()
        cacheFile.writeBytes(sealer.seal(frla.toByteArray(Charsets.UTF_8)))
        loggedIn = true
    }

    /** Runs [block] with the token. When Meta ended its session, forgets the token and runs [block] once more with a fresh one. */
    suspend inline fun <T> withToken(block: (Token) -> T): T {
        val token = get()
        return try {
            block(token)
        } catch (error: SessionEnded) {
            forget(token)
            block(get())
        }
    }
}
