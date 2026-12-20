package com.macedonga.visor.data.assistant

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.macedonga.visor.data.assistant.api.ResponsesAnswer
import com.macedonga.visor.data.assistant.api.ResponsesRequest
import com.macedonga.visor.data.assistant.api.element
import com.macedonga.visor.data.assistant.mcp.OAuth
import com.macedonga.visor.data.assistant.mcp.OAuthError
import com.macedonga.visor.data.assistant.mcp.awaitLoopback
import com.macedonga.visor.data.assistant.mcp.loopbackSocket
import com.macedonga.visor.domain.model.assistant.ChatGptRefusal
import com.macedonga.visor.domain.model.assistant.ChatGptSignIn
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.model.assistant.ModelRefused
import com.macedonga.visor.domain.model.assistant.ModelsError
import com.macedonga.visor.domain.model.assistant.OPENAI_API
import com.macedonga.visor.domain.model.assistant.Refusal
import com.macedonga.visor.domain.repository.assistant.ChatGptRepository
import com.macedonga.visor.domain.util.BooleanField
import com.macedonga.visor.domain.util.LongField
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Sign in with ChatGPT: the person's Plus or Pro plan pays for the answers instead of an API key. OpenAI's flow for
 * open-source apps: a public client registered on first sign-in, PKCE, a loopback redirect on 127.0.0.1, then the
 * Responses API with the access token, streamed and stored nowhere.
 */
@Singleton
class ChatGptPlan @Inject constructor(@ApplicationContext context: Context, private val store: AssistantConfigStore) : ChatGptRepository {

    private val prefs = context.getSharedPreferences("chatgpt_plan", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokens = Mutex()
    private var flow: Job? = null

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 32)
    /** What the sign-in and the plan did, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    private val _signIn = MutableStateFlow<ChatGptSignIn>(ChatGptSignIn.Idle)
    override val signIn: StateFlow<ChatGptSignIn> = _signIn.asStateFlow()

    private val _limited = MutableStateFlow(false)
    private val _notShared = MutableStateFlow(false)

    override val notShared: StateFlow<Boolean> = _notShared.asStateFlow()
    override val limited: StateFlow<Boolean> = _limited.asStateFlow()

    private val _noteShown = MutableStateFlow(prefs.getBoolean(NOTE, false))
    override val noteShown: StateFlow<Boolean> = _noteShown.asStateFlow()

    override fun noteSeen() {
        _noteShown.value = true
        prefs.edit().putBoolean(NOTE, true).apply()
    }

    override fun start() {
        flow?.cancel()
        flow = scope.launch {
            try {
                try {
                    authorize()
                } catch (refused: TokenRefused) {
                    note("the code was refused (${refused.message}); asking again with the registered app id")
                    authorize()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val words = e.message ?: e.javaClass.simpleName
                note("sign-in failed: $words")
                _signIn.value = ChatGptSignIn.Failed(ChatGptRefusal.OTHER, words)
            }
        }
    }

    /** One pass through the browser and the token endpoint. */
    private suspend fun authorize() {
        val socket = runCatching { loopbackSocket(PORT) }.getOrElse { loopbackSocket(0) }
        try {
            val redirect = "http://127.0.0.1:${socket.localPort}$CALLBACK"
            val known = prefs.getString(CLIENT, null)
            val state = OAuth.secret(32)
            val nonce = OAuth.secret(32)
            val verifier = OAuth.secret(64)
            val page = Uri.parse(AUTHORIZE).buildUpon()
                .appendQueryParameter("client_id", known ?: DYNAMIC_CLIENT)
                .apply { if (known == null) appendQueryParameter("agent_name_hint", "Visor") }
                .appendQueryParameter("ext_agent_host_id", hostId())
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", redirect)
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("resource", OPENAI_API)
                .appendQueryParameter("state", state)
                .appendQueryParameter("nonce", nonce)
                .appendQueryParameter("code_challenge", OAuth.challengeOf(verifier))
                .appendQueryParameter("code_challenge_method", "S256")
                .apply { prefs.getString(EMAIL, null)?.let { appendQueryParameter("login_hint", it) } }
                .build().toString()
            note("signing in " + (if (known == null) "as a new app" else "as app $known") + ", back on port ${socket.localPort}")
            _signIn.value = ChatGptSignIn.Waiting(page)
            val back = withTimeoutOrNull(SIGN_IN_MS) { awaitLoopback(socket, CALLBACK) }
            if (back == null) {
                note("no answer from the browser in ${SIGN_IN_MS / 60_000} minutes")
                _signIn.value = ChatGptSignIn.Idle
                return
            }
            _signIn.value = ChatGptSignIn.Finishing
            val uri = Uri.parse(back)
            check(param(uri, "state") == state) { "the answer was not for this sign-in" }
            when (val error = param(uri, "error")) {
                null -> Unit
                "access_denied" -> {
                    note("consent declined")
                    _signIn.value = ChatGptSignIn.Failed(ChatGptRefusal.DECLINED)
                    return
                }
                else -> error(listOfNotNull(error, param(uri, "error_description")).joinToString(": "))
            }
            val issued = param(uri, "client_id")
            note("the browser came back" + (issued?.let { ", app id $it" } ?: ", no app id"))
            check(known == null || issued == null || issued == known) { "the answer came for another app ($issued)" }
            val client = known ?: issued ?: error("no app id came back")
            prefs.edit().putString(CLIENT, client).apply()
            val code = param(uri, "code") ?: error("no code came back")
            val t = form(
                "grant_type" to "authorization_code", "client_id" to client, "code" to code, "code_verifier" to verifier,
                "redirect_uri" to redirect, "resource" to OPENAI_API,
            )
            val granted = t.scope.ifEmpty { uri.getQueryParameter("scope").orEmpty() }
            if (USE_SCOPE !in granted.split(' ', '+')) {
                note("signed in, but the plan was not granted (scope: $granted)")
                _signIn.value = ChatGptSignIn.Failed(ChatGptRefusal.NOT_ELIGIBLE)
                return
            }
            val claims = idClaims(t.idToken)
            // Straight from the token endpoint over TLS (OIDC Core 3.1.3.7): the claims are checked, not the signature.
            check(claims.nonce == nonce) { "the sign-in was not this one" }
            check(claims.audience.contains(client)) { "the sign-in was for another app" }
            check(claims.iss.startsWith(ISSUER)) { "the sign-in came from ${claims.iss}" }
            keep(t)
            val email = claims.email.ifEmpty { claims.name }.ifEmpty { "ChatGPT" }
            prefs.edit().putString(EMAIL, email).putString(ID_TOKEN, t.idToken).apply()
            note("signed in")
            _limited.value = false
            _notShared.value = false
            store.update { it.copy(chatGpt = email) }
            _signIn.value = ChatGptSignIn.Idle
        } finally {
            runCatching { socket.close() }
        }
    }

    override fun leftBrowser() {
        val s = _signIn.value
        if (s is ChatGptSignIn.Waiting && s.url == shown) _signIn.value = ChatGptSignIn.Idle
    }

    // The page the screen opened; one not opened yet, such as the second pass's, is still to be shown.
    @Volatile private var shown = ""

    override fun pageOpened(url: String) {
        shown = url
    }

    override fun cancel() {
        flow?.cancel()
        flow = null
        _signIn.value = ChatGptSignIn.Idle
    }

    override fun signOut() {
        cancel()
        prefs.edit().remove(ACCESS).remove(REFRESH).remove(EXPIRES).remove(ID_TOKEN).apply()
        _limited.value = false
        _notShared.value = false
        store.update { it.copy(chatGpt = "") }
    }

    /** The ChatGPT plan registration and tokens for an encrypted backup, or null when never set up. */
    fun exportState(): ChatGptState? {
        val client = prefs.getString(CLIENT, null).orEmpty()
        val access = prefs.getString(ACCESS, null).orEmpty()
        val refresh = prefs.getString(REFRESH, null).orEmpty()
        if (client.isEmpty() && access.isEmpty() && refresh.isEmpty()) return null
        return ChatGptState(
            prefs.getString(HOST, null).orEmpty(), client, access, refresh, prefs.getLong(EXPIRES, 0L),
            prefs.getString(ID_TOKEN, null).orEmpty(), prefs.getString(EMAIL, null).orEmpty(), prefs.getBoolean(NOTE, false),
        )
    }

    /** Restores ChatGPT plan registration and tokens from an encrypted backup. */
    fun importState(state: ChatGptState) {
        cancel()
        val editor = prefs.edit()
        val texts = mapOf(
            HOST to state.hostId, CLIENT to state.clientId, ACCESS to state.access, REFRESH to state.refresh,
            ID_TOKEN to state.idToken, EMAIL to state.email,
        )
        for ((key, text) in texts) if (text.isNotEmpty()) editor.putString(key, text)
        state.expiresAt?.let { editor.putLong(EXPIRES, it) }
        state.noteShown?.let {
            editor.putBoolean(NOTE, it)
            _noteShown.value = it
        }
        editor.apply()
        _limited.value = false
        _notShared.value = false
        if (state.access.isNotEmpty() && state.email.isNotEmpty()) store.update { it.copy(chatGpt = state.email) }
    }

    /** The models the plan offers to this account, in the plan's order. */
    suspend fun models(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val http = URL("$OPENAI_API/models").openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 5_000
            http.readTimeout = 15_000
            http.setRequestProperty("Authorization", "Bearer ${token()}")
            val code = http.responseCode
            val text = (if (code in 200..299) http.inputStream else http.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) {
                note("the model list answered $code: ${text.take(200)}")
                throw ModelsError(refused = code == 401 || code == 403, message = problem(code, text))
            }
            // {"models": [{slug, display_name, visibility}]}: the ones to show are "list", in the server's order.
            val models = VisorJson.decodeFromString<PlanModels>(text).models
                .filter { it.visibility == "list" && it.slug.isNotBlank() }
                .map { ModelInfo(it.slug, it.displayName.ifBlank { it.slug }, 0) }
            if (models.isEmpty()) note("the model list named no models: ${text.take(300)}")
            models
        } finally {
            http.disconnect()
        }
    }

    /**
     * One Responses API call paid by the plan: streamed, as the plan requires, and read to its last event. The final
     * response object, or an error worded as the other providers' are.
     */
    internal suspend fun respond(body: ResponsesRequest): ResponsesAnswer {
        val request = body.copy(stream = true, store = false)
        var refreshed = false
        while (true) {
            val (code, answer) = stream(request, token())
            if (code == 401 && !refreshed) {
                refreshed = true
                tokens.withLock { refresh() }
                continue
            }
            return answer
        }
    }

    /** The access token, renewed when it is about to run out. */
    private suspend fun token(): String = tokens.withLock {
        val access = prefs.getString(ACCESS, null)
        if (store.config.value.chatGpt.isEmpty() || access == null) error("not signed in to ChatGPT")
        if (System.currentTimeMillis() < prefs.getLong(EXPIRES, 0) - RENEW_EARLY_MS) access else refresh()
    }

    /** A new access token and its replacement refresh token; a refused refresh means signing in again. */
    private suspend fun refresh(): String {
        val client = prefs.getString(CLIENT, null)
        val refresh = prefs.getString(REFRESH, null)
        if (client == null || refresh == null) expired()
        // OpenAI rotates the refresh token once it answers: a turn cancelled meanwhile must not drop the new one,
        // or the next renewal reuses the old token and is refused (#103).
        val t = withContext(NonCancellable) {
            try {
                form("grant_type" to "refresh_token", "client_id" to client, "refresh_token" to refresh, "resource" to OPENAI_API)
            } catch (e: TokenRefused) {
                note("the session could not be renewed (${e.message}); signed out")
                expired()
            }.also(::keep)
        }
        return t.access
    }

    private fun expired(): Nothing {
        prefs.edit().remove(ACCESS).remove(REFRESH).remove(EXPIRES).remove(ID_TOKEN).apply()
        store.update { it.copy(chatGpt = "") }
        _signIn.value = ChatGptSignIn.Failed(ChatGptRefusal.EXPIRED)
        error("the ChatGPT sign-in expired; sign in again in Meta AI settings")
    }

    private fun keep(t: PlanTokens) {
        prefs.edit()
            .putString(ACCESS, t.access)
            .apply { if (t.refreshToken.isNotEmpty()) putString(REFRESH, t.refreshToken) }
            .putLong(EXPIRES, System.currentTimeMillis() + (t.expiresIn ?: 3600) * 1000)
            .commit()
    }

    private fun hostId(): String = prefs.getString(HOST, null) ?: ("urn:uuid:" + UUID.randomUUID()).also { prefs.edit().putString(HOST, it).commit() }

    /** A form post to the token endpoint. */
    private suspend fun form(vararg fields: Pair<String, String>): PlanTokens = withContext(Dispatchers.IO) {
        val http = URL(TOKEN).openConnection() as HttpURLConnection
        try {
            http.requestMethod = "POST"
            http.connectTimeout = 10_000
            http.readTimeout = 20_000
            http.doOutput = true
            http.setRequestProperty("content-type", "application/x-www-form-urlencoded")
            http.setRequestProperty("accept", "application/json")
            http.outputStream.use { out ->
                out.write(fields.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }.toByteArray())
            }
            val code = http.responseCode
            val text = (if (code in 200..299) http.inputStream else http.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) {
                val refusal = OAuthError.of(text) ?: OAuthError()
                val words = listOf(refusal.error, refusal.description).filter { it.isNotEmpty() }.joinToString(": ")
                if (refusal.error in REFUSED_GRANTS) throw TokenRefused(words)
                error(words.ifEmpty { "the sign-in answered $code" })
            }
            VisorJson.decodeFromString<PlanTokens>(text)
        } finally {
            http.disconnect()
        }
    }

    /** The streamed call: the HTTP status and the final response; a stream that fails throws its error. */
    private suspend fun stream(body: ResponsesRequest, token: String): Pair<Int, ResponsesAnswer> = suspendCancellableCoroutine { call ->
        val http = URL("$OPENAI_API/responses").openConnection() as HttpURLConnection
        call.invokeOnCancellation { thread { http.disconnect() } }
        try {
            http.requestMethod = "POST"
            http.connectTimeout = 5_000
            http.readTimeout = 45_000
            http.doOutput = true
            http.setRequestProperty("content-type", "application/json")
            http.setRequestProperty("accept", "text/event-stream")
            http.setRequestProperty("Authorization", "Bearer $token")
            http.outputStream.use { it.write(VisorJson.encodeToString(body).toByteArray()) }
            val code = http.responseCode
            if (code == 401) {
                call.resume(401 to ResponsesAnswer())
                return@suspendCancellableCoroutine
            }
            if (code !in 200..299) {
                val text = http.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
                failed(code, runCatching { VisorJson.decodeFromString<PlanFailure>(text) }.getOrNull())
            }
            var done: ResponsesAnswer? = null
            val items = ArrayList<JsonObject>()
            val deltas = StringBuilder()
            val seen = linkedMapOf<String, Int>()
            http.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!line.startsWith("data:")) continue
                    val event = runCatching { VisorJson.decodeFromString<PlanEvent>(line.removePrefix("data:").trim()) }.getOrNull() ?: continue
                    seen[event.type] = (seen[event.type] ?: 0) + 1
                    when (event.type) {
                        "response.output_item.done" -> event.item?.let(items::add)
                        "response.output_text.delta" -> deltas.append(event.delta)
                        "response.completed", "response.incomplete" -> {
                            done = VisorJson.decodeFromJsonElement<ResponsesAnswer>(requireNotNull(event.response) { "the answer came without a response" })
                            break
                        }
                        // Mid-stream there is no status: a failure counts as the server's, unless failed() knows better.
                        "response.failed" -> failed(502, event.response?.let { VisorJson.decodeFromJsonElement<PlanFailure>(it) })
                        "error" -> failed(502, VisorJson.decodeFromString<PlanFailure>(line.removePrefix("data:").trim()))
                    }
                }
            }
            var answer = done ?: error("the answer stopped before it was complete")
            // OpenAI's own client reads the answer from the stream, not from the last event: the items, else the text.
            if (answer.output.isEmpty()) {
                when {
                    items.isNotEmpty() -> answer = answer.copy(output = items)
                    deltas.isNotEmpty() -> answer = answer.copy(output = listOf(element(OutputMessage(deltas.toString())).jsonObject))
                    else -> note("an answer came back with no output (${answer.status}; events ${seen.entries.joinToString { "${it.key} x${it.value}" }})")
                }
            }
            _limited.value = false
            _notShared.value = false
            call.resume(code to answer)
        } catch (error: Exception) {
            call.resumeWithException(error)
        } finally {
            http.disconnect()
        }
    }

    /** An error from the plan, worded as the other providers' are; a reached limit is kept for the settings to show. */
    private fun failed(status: Int, body: PlanFailure?): Nothing {
        // A response carries its error; a stream's error event is one.
        val err = body?.inner ?: body
        val code = err?.code.orEmpty()
        if (code == LIMIT) {
            if (!_limited.value) note("usage limit reached")
            _limited.value = true
            throw ModelRefused(429, "ChatGPT usage limit reached", Refusal.LIMIT)
        }
        if (code == NOT_ELIGIBLE) {
            if (!_notShared.value) note("ChatGPT does not share the plan with Visor; its usage setting for Visor decides")
            _notShared.value = true
            throw ModelRefused(403, "ChatGPT does not share this account's plan with Visor", Refusal.PLAN)
        }
        val words = err?.message.orEmpty().ifEmpty { body?.detail.orEmpty() }.ifEmpty { code }
        // A capability the plan does not offer, such as a tool, is refused as a server refuses a field.
        val shown = if (code == UNSUPPORTED) 400 else status
        error("the model answered $shown: ${words.ifEmpty { "no reason given" }}")
    }

    private fun problem(code: Int, text: String): String {
        val failure = runCatching { VisorJson.decodeFromString<PlanFailure>(text) }.getOrNull()
        return failure?.inner?.message.orEmpty().ifEmpty { failure?.detail.orEmpty() }.ifEmpty { "HTTP $code" }
    }

    private class TokenRefused(code: String) : IOException(code)

    private companion object {
        const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
        const val TOKEN = "https://auth.openai.com/api/accounts/oauth/token"
        const val ISSUER = "https://auth.openai.com"
        const val DYNAMIC_CLIENT = "dynamic_agent_client"
        const val USE_SCOPE = "chatgpt.tokens.use.direct"
        const val SCOPES = "openid profile email offline_access resource.invoke $USE_SCOPE"
        const val CALLBACK = "/auth/callback"
        const val PORT = 1455
        const val SIGN_IN_MS = 10 * 60_000L
        const val RENEW_EARLY_MS = 2 * 60_000L
        const val LIMIT = "subscription_sharing_usage_limit_exceeded"
        const val NOT_ELIGIBLE = "subscription_sharing_user_not_eligible"
        const val UNSUPPORTED = "subscription_sharing_unsupported_capability"
        val REFUSED_GRANTS = setOf("invalid_grant", "refresh_token_reused", "refresh_token_expired", "refresh_token_invalidated")

        const val HOST = "host_id"
        const val CLIENT = "client_id"
        const val ACCESS = "access"
        const val REFRESH = "refresh"
        const val EXPIRES = "expires_at"
        const val ID_TOKEN = "id_token"
        const val EMAIL = "email"
        const val NOTE = "plan_note_shown"

        /** A callback parameter as it came: only %-escapes decoded, so nothing in a code can turn into a space. */
        fun param(uri: Uri, name: String): String? = uri.encodedQuery?.split('&')?.firstNotNullOfOrNull { pair ->
            if (Uri.decode(pair.substringBefore('=')) == name) Uri.decode(pair.substringAfter('=', "")) else null
        }

        fun idClaims(jwt: String): IdClaims {
            val payload = jwt.split('.').getOrNull(1) ?: error("no identity came back")
            return VisorJson.decodeFromString<IdClaims>(String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)))
        }
    }
}

/** The plan's registration and tokens. Backups hold these names; what one leaves out stays as it is. */
@Serializable
data class ChatGptState(
    @SerialName("host_id") val hostId: String = "",
    @SerialName("client_id") val clientId: String = "",
    val access: String = "",
    val refresh: String = "",
    @SerialName("expires_at") val expiresAt: LongField = null,
    @SerialName("id_token") val idToken: String = "",
    val email: String = "",
    @SerialName("plan_note_shown") val noteShown: BooleanField = null,
)

@Serializable
private class PlanTokens(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") @Serializable(LooseString::class) val refreshToken: String = "",
    @SerialName("id_token") @Serializable(LooseString::class) val idToken: String = "",
    @SerialName("expires_in") val expiresIn: LongField = null,
    @Serializable(LooseString::class) val scope: String = "",
) {
    val access: String get() = accessToken.ifEmpty { throw SerializationException("the sign-in gave no token") }
}

/** What the identity token says. */
@Serializable
private class IdClaims(
    val nonce: String = "",
    val iss: String = "",
    val email: String = "",
    val name: String = "",
    // One name, or a list of them.
    private val aud: JsonElement? = null,
) {
    val audience: List<String>
        get() = (aud as? JsonArray ?: listOfNotNull(aud)).mapNotNull { (it as? JsonPrimitive)?.content }
}

@Serializable
private class PlanModels(@Serializable(LooseList::class) val models: List<Entry> = emptyList()) {
    @Serializable
    class Entry(
        @Serializable(LooseString::class) val slug: String = "",
        @SerialName("display_name") @Serializable(LooseString::class) val displayName: String = "",
        @Serializable(LooseString::class) val visibility: String = "",
    )
}

/** One event of a streamed answer. */
@Serializable
private class PlanEvent(
    @Serializable(LooseString::class) val type: String = "",
    val item: JsonObject? = null,
    @Serializable(LooseString::class) val delta: String = "",
    val response: JsonObject? = null,
)

/** An error as the plan words it: by itself, or in an answer's "error". */
@Serializable
private class PlanFailure(
    private val error: JsonElement? = null,
    @Serializable(LooseString::class) val code: String = "",
    @Serializable(LooseString::class) val message: String = "",
    @Serializable(LooseString::class) val detail: String = "",
) {
    val inner: PlanFailure? get() = (error as? JsonObject)?.let { VisorJson.decodeFromJsonElement<PlanFailure>(it) }
}

/** An answer put together from its deltas, as the service would have sent it. */
@Serializable
private class OutputMessage(val content: List<Text>) {
    val type = "message"
    val role = "assistant"

    constructor(text: String) : this(listOf(Text(text)))

    @Serializable
    class Text(val text: String) {
        val type = "output_text"
    }
}
