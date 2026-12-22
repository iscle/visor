package com.macedonga.visor.data.account

import android.content.Context
import android.os.Build
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.identity.MetaPost
import com.macedonga.visor.data.identity.pyUrlencode
import com.macedonga.visor.data.identity.token.MetaAuth
import com.macedonga.visor.data.identity.token.SessionEnded
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.identity.token.WebLoginSource
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.DefaultDispatcher
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.login.HttpPost
import com.macedonga.visor.domain.login.bloks.BloksClient
import com.macedonga.visor.domain.login.bloks.BloksHost
import com.macedonga.visor.domain.login.bloks.BloksSession
import com.macedonga.visor.domain.model.account.AuthorizeRequest
import com.macedonga.visor.domain.model.account.LoginStatus
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.util.IntField
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** The Meta login, sealed on disk. */
@Singleton
class DefaultLoginRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    stores: Stores,
    private val log: DefaultEventLogRepository,
    private val transport: MetaPost,
    auth: MetaAuth,
    scopes: CoroutineScopes,
    @param:DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : LoginRepository {
    private val savedDeviceId = stores.part(Shelf.SETTINGS, "meta_device_id", "")

    val source = WebLoginSource(
        cacheFile = File(context.filesDir, "meta_login.sealed"),
        sealer = KeystoreSealer(alias = "visor.meta.login"),
        auth = auth,
        deviceId = { deviceId },
    )

    private val scope = scopes.io("MetaLogin")

    private val _status = MutableStateFlow<LoginStatus>(LoginStatus.LoggedOut)
    override val status: StateFlow<LoginStatus> = _status.asStateFlow()

    override var pending: AuthorizeRequest? = null
        private set

    init {
        refresh()
    }

    override fun refresh() {
        scope.launch {
            if (_status.value !is LoginStatus.Working) _status.value =
                if (source.hasCachedLogin) LoginStatus.LoggedIn else LoginStatus.LoggedOut
        }
    }

    override fun begin(): AuthorizeRequest = source.begin().also {
        pending = it
        log.add("Login: opening Meta's login page")
    }

    override fun trace(): String? =
        traceFile(context).takeIf { it.exists() && it.length() > 0 }?.readText()

    /** One query on Meta's ar GraphQL as the user, its answer as text. A token Meta has dropped is replaced, once. */
    suspend fun graphql(name: String, doc: String, variables: String): String {
        val body = linkedMapOf(
            "fb_api_req_friendly_name" to name,
            "client_doc_id" to doc,
            "variables" to variables,
            "method" to "post",
            "locale" to Locale.getDefault().toString(),
            "pretty" to "false",
            "format" to "json",
        ).pyUrlencode().toByteArray()
        return source.withToken { token ->
            post(token, body).also { answer ->
                // OAuthException 190: the session behind the token has ended.
                if (runCatching { VisorJson.decodeFromString<Answer>(answer).error?.code }.getOrNull() == 190) throw SessionEnded()
            }
        }
    }

    @Serializable
    private class Answer(val error: GraphError? = null)

    @Serializable
    private class GraphError(val code: IntField = null)

    private suspend fun post(token: Token, body: ByteArray): String =
        String(
            transport.post(
                GRAPH_URL,
                mapOf(
                    "Authorization" to "OAuth ${token.value}",
                    "Content-Type" to "application/x-www-form-urlencoded"
                ),
                body
            ).body
        )

    override fun nativeSession(darkMode: Boolean, host: BloksHost): BloksSession {
        // Debug builds keep every answer, so a screen that misbehaves on a phone can be read afterwards.
        val dump = File(context.filesDir, "bloks").takeIf { BuildConfig.DEBUG }?.apply {
            deleteRecursively()
            mkdirs()
        }
        var answers = 0
        val http = HttpPost { url, headers, body ->
            transport.post(url, headers, body).also { reply ->
                dump?.let {
                    File(
                        it,
                        "%02d-%s.json".format(
                            ++answers,
                            headers["X-FB-Friendly-Name"].orEmpty().substringAfterLast('.')
                        )
                    ).writeBytes(reply.body)
                }
            }
        }
        val client = BloksClient(
            token = BuildConfig.META_FRL_TOKEN,
            locale = Locale.getDefault().toString(),
            apiLevel = Build.VERSION.SDK_INT,
            performanceClass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.VERSION.MEDIA_PERFORMANCE_CLASS else null,
            http = http,
        )
        val trace = traceFile(context).apply {
            parentFile?.mkdirs()
            writeText("")
        }
        val started = System.currentTimeMillis()
        return BloksSession(
            client,
            deviceId,
            darkMode,
            scriptDispatcher = defaultDispatcher,
            networkDispatcher = ioDispatcher,
            log = { line -> log.add("Login: $line") },
            trace = { line ->
                // A login is a few thousand lines; past a few megabytes something is looping and the rest says nothing new.
                if (trace.length() < TRACE_LIMIT) {
                    runCatching {
                        trace.appendText(
                            "%7.3f  %s\n".format(
                                (System.currentTimeMillis() - started) / 1000.0,
                                line
                            )
                        )
                    }
                }
            },
            host = host,
        )
    }

    override fun finishNative(outcome: BloksSession.Outcome) {
        pending = null
        when (outcome) {
            is BloksSession.Outcome.Cancelled -> {
                log.add("Login: closed before the end")
                refresh()
            }

            is BloksSession.Outcome.Failed -> {
                log.add("Login failed: ${outcome.reason}")
                _status.value = LoginStatus.Failed
            }

            is BloksSession.Outcome.Code -> complete("Login: Meta handed a code; exchanging it") {
                source.finishCode(
                    outcome.code
                )
            }

            is BloksSession.Outcome.Token -> complete("Login: Meta handed the account token") {
                source.finishToken(
                    outcome.accessToken
                )
            }
        }
    }

    private fun complete(note: String, work: suspend () -> Unit) {
        _status.value = LoginStatus.Working
        scope.launch {
            _status.value = try {
                log.add(note)
                work()
                log.add("Login: logged in to Meta")
                LoginStatus.LoggedIn
            } catch (error: Exception) {
                log.add("Login failed: ${error.message}")
                LoginStatus.Failed
            }
        }
    }

    companion object {
        private const val TRACE_LIMIT = 4L * 1024 * 1024
        private const val GRAPH_URL = "https://ar-genai.graph.meta.com/graphql"

        /** Every Bloks call of the last native login, shared with the event log. */
        fun traceFile(context: Context): File = File(context.filesDir, "bloks-trace.log")
    }

    /** One id per install, as the Meta app keeps its `device_id`: the login's server state is tied to it. */
    val deviceId: String
        get() {
            if (savedDeviceId.value.isEmpty()) savedDeviceId.update {
                it.ifEmpty {
                    UUID.randomUUID().toString()
                }
            }
            return savedDeviceId.value
        }

    /** The cached FRLA and its device id for an encrypted backup, or null when logged out. */
    fun exportLogin(): Pair<String, String>? {
        val frla = source.cachedToken() ?: return null
        return frla to deviceId
    }

    /** Restores a cached Meta login from an encrypted backup, resealing it under this phone's keystore. */
    fun restoreLogin(frla: String, deviceId: String?) {
        if (!deviceId.isNullOrBlank()) savedDeviceId.update { deviceId }
        source.finishToken(frla)
        _status.value = LoginStatus.LoggedIn
        log.add("Login: restored Meta login from backup")
    }

    override fun logOut() {
        source.logOut()
        _status.value = LoginStatus.LoggedOut
        log.add("Login: logged out of Meta")
    }
}
