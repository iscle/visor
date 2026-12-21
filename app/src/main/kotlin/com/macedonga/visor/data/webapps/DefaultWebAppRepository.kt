package com.macedonga.visor.data.webapps

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.macedonga.visor.R
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.smartglass.smartglassbrowser.WebappGetCookiesRequest
import com.macedonga.visor.data.proto.meta.smartglass.smartglassbrowser.WebappManageAppsRequest
import com.macedonga.visor.data.proto.meta.smartglass.smartglassbrowser.webappAppInfo
import com.macedonga.visor.data.proto.meta.smartglass.smartglassbrowser.webappManageAppsResponse
import com.macedonga.visor.data.proto.meta.smartglass.smartglassbrowser.webappSetCookiesRequest
import com.macedonga.visor.data.proto.oculus.settings.Image
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.apps.AddResult
import com.macedonga.visor.domain.model.apps.WebApp
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.ProtoField
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.model.settings.asBool
import com.macedonga.visor.domain.model.settings.encodeProto
import com.macedonga.visor.domain.model.settings.parseProto
import com.macedonga.visor.domain.repository.apps.WebAppRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** svc55074, the Display's web apps in partner_app_settings; Visor changes only the entries it adds, removes or renames. */
@Singleton
class DefaultWebAppRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: Provider<DefaultGlassesRepository>,
    private val settings: Provider<DefaultGlassesSettingsRepository>,
    private val scans: WebBleScans,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder, WebAppRepository {
    private val scope = scopes.default("WebApps")
    override val apps: StateFlow<List<WebApp>> by lazy {
        settings.get().state.map { appsIn(inForce(it)) }
            .stateIn(scope, SharingStarted.Eagerly, appsIn(inForce(settings.get().state.value)))
    }
    private val lock = Any()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) {
            scans.stop(message.info.channelId)
            if (message.payload.isEmpty()) return
        }
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_MANAGE -> {
                val request =
                    runCatching { WebappManageAppsRequest.parseFrom(message.payload) }.getOrNull()
                        ?: return
                connection.send(reply, manage(request), messageType = MT_MANAGE_RESPONSE)
            }
            // None: the phone's jar is no web app's business, whatever address it names.
            MT_GET_COOKIES -> {
                val request =
                    runCatching { WebappGetCookiesRequest.parseFrom(message.payload) }.getOrNull()
                        ?: return
                val none =
                    webappSetCookiesRequest { requestId = request.requestId; url = request.url }
                connection.send(reply, none.toByteArray(), messageType = MT_SET_COOKIES)
            }

            WebBleScans.MT_START -> scans.start(connection, message.info.channelId, message.payload)
            WebBleScans.MT_STOP -> scans.stop(message.info.channelId)
            else -> log.add("Web apps: type ${message.info.messageType} not served")
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        scans.stop(channelId)
    }

    override fun add(name: String, url: String, manifest: String?): AddResult {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host.isNullOrEmpty()) return AddResult.NOT_HTTPS
        synchronized(lock) {
            val fields =
                current() ?: return if (ready()) AddResult.UNREADABLE else AddResult.NOT_CONNECTED
            val list = apps(fields)
            if (list.any { it.url == url }) return AddResult.EXISTS
            if (list.size >= MAX_APPS) return AddResult.FULL
            val keys = fields.mapNotNull(::entryKey).toSet()
            val key = generateSequence(0) { it + 1 }.map { "$PREFIX$it" }.first { it !in keys }
            // DisplayConfig {1 item {1 title}, 2 url, 3 signedWebAppManifest}: the manifest goes in as the catalogue sent it.
            val config = listOfNotNull(
                message(1, listOf(text(1, name.ifEmpty { uri.host.orEmpty() }))),
                text(2, url),
                manifest?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
                    ?.let { ProtoField(3, 2, bytes = it) },
            )
            if (!write(
                    fields + message(
                        DISPLAY_CONFIGS,
                        listOf(text(1, key), message(2, config))
                    )
                )
            ) return AddResult.NOT_CONNECTED
            val s = settings.get()
            if (!s.value(DEVELOPER_MODE).asBool() && !s.write(
                    DEVELOPER_MODE,
                    "true"
                )
            ) log.add("Web apps: developer mode did not go on")
        }
        log.add("Web apps: added ${uri.host}")
        return AddResult.ADDED
    }

    override fun remove(key: String): Boolean = synchronized(lock) {
        val fields = current() ?: return false
        val rest = fields.filterNot { it.number == DISPLAY_CONFIGS && entryKey(it) == key }
        rest.size != fields.size && write(rest)
    }

    private fun rename(key: String, name: String): Boolean = synchronized(lock) {
        val fields = current() ?: return false
        if (name.isEmpty() || fields.none { entryKey(it) == key }) return false
        write(fields.map { f -> if (entryKey(f) == key) renamed(f, name) else f })
    }

    private fun ready() =
        connection.get().state.value.link == LinkState.READY && settings.get().state.value.readAt != null

    /** The setting as it is now, read into fields; null when it cannot be changed safely (not connected, unreadable). */
    private fun current(): List<ProtoField>? {
        if (!ready()) return null
        val value = inForce(settings.get().state.value)
        if (value.isEmpty()) return emptyList()
        return runCatching { Base64.decode(value, Base64.NO_WRAP) }.getOrNull()?.let(ByteArray::parseProto)
    }

    /** The value written last if the glasses have not confirmed it yet, else what they hold. */
    private fun inForce(state: SettingsState): String =
        state.pending[SETTING] ?: state.stored[SETTING].orEmpty()

    private fun write(fields: List<ProtoField>): Boolean {
        val sent = settings.get()
            .write(SETTING, Base64.encodeToString(fields.encodeProto(), Base64.NO_WRAP))
        if (!sent) log.add("Web apps: the list did not go to the glasses")
        return sent
    }

    private fun manage(request: WebappManageAppsRequest): ByteArray {
        fun answer(error: String? = null, apps: List<WebApp> = emptyList()): ByteArray =
            webappManageAppsResponse {
                requestId = request.requestId
                success = error == null
                error?.let { this.errorMsg = it }
                for (app in apps) this.apps += webappAppInfo {
                    partnerKey = app.key
                    appName = app.name
                    appUrl = app.url
                    iconUrl = app.icon
                }
            }.toByteArray()

        val key = request.partnerKey
        val name = request.appName
        return when (request.actionValue) {
            ACTION_CREATE -> when (add(name, request.appUrl)) {
                AddResult.ADDED, AddResult.EXISTS -> answer()
                AddResult.NOT_HTTPS -> answer(context.getString(R.string.webapps_not_https))
                AddResult.FULL -> answer(context.getString(R.string.webapps_full))
                AddResult.NOT_CONNECTED, AddResult.UNREADABLE -> answer(context.getString(R.string.webapps_unreadable))
            }

            ACTION_DELETE -> if (remove(key)) answer() else answer(context.getString(R.string.webapps_err_missing))
            ACTION_LIST -> answer(apps = apps.value)
            ACTION_UPDATE -> if (rename(
                    key,
                    name
                )
            ) answer() else answer(context.getString(R.string.webapps_err_missing))
            // OPEN goes from the phone to the glasses only.
            ACTION_OPEN -> answer(context.getString(R.string.webapps_err_open))
            // Developer mode goes on with the first web app Visor adds.
            ACTION_DEV_MODE_STATUS -> answer()
            else -> answer(context.getString(R.string.webapps_err_unknown))
        }
    }

    /** PartnerAppSettings {3 displayConfigs: map entry {1 key, 2 DisplayConfig {1 Item {1 title, 2 icon: Image {1 uri}}, 2 url}}}. */
    private fun appsIn(value: String): List<WebApp> =
        value.takeIf { it.isNotEmpty() }
            ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
            ?.let(ByteArray::parseProto)?.let(::apps).orEmpty()

    private fun apps(fields: List<ProtoField>): List<WebApp> =
        fields.filter { it.number == DISPLAY_CONFIGS }.mapNotNull { entry ->
            val e = entry.bytes.parseProto() ?: return@mapNotNull null
            val key =
                e.firstOrNull { it.number == 1 }?.bytes?.decodeToString() ?: return@mapNotNull null
            val config =
                e.firstOrNull { it.number == 2 }?.bytes?.let(ByteArray::parseProto) ?: return@mapNotNull null
            val url = config.firstOrNull { it.number == 2 }?.bytes?.decodeToString()
                ?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val item = config.firstOrNull { it.number == 1 }?.bytes?.let(ByteArray::parseProto).orEmpty()
            val name = item.firstOrNull { it.number == 1 }?.bytes?.decodeToString().orEmpty()
            WebApp(
                key,
                name.ifEmpty { Uri.parse(url).host.orEmpty() },
                url,
                item.firstOrNull { it.number == 2 }?.bytes?.let(::iconUri).orEmpty()
            )
        }

    /** Item.icon is an Image: its uri, or nothing when it does not read as one. */
    private fun iconUri(bytes: ByteArray): String? = runCatching { Image.parseFrom(bytes).uri }.getOrNull()

    /** [entry] with its item's title set to [name]; every other field kept as it was. */
    private fun renamed(entry: ProtoField, name: String): ProtoField {
        val e = entry.bytes.parseProto() ?: return entry
        return message(DISPLAY_CONFIGS, e.map { f ->
            val config = if (f.number == 2) f.bytes.parseProto() else null
            if (config == null) f else message(2, config.map { c ->
                val item = if (c.number == 1) c.bytes.parseProto() else null
                if (item == null) c else message(
                    1,
                    listOf(text(1, name)) + item.filterNot { it.number == 1 })
            })
        })
    }

    private fun entryKey(entry: ProtoField): String? =
        entry.takeIf { it.number == DISPLAY_CONFIGS }?.let { it.bytes.parseProto() }
            ?.firstOrNull { it.number == 1 }?.bytes?.decodeToString()

    private fun text(number: Int, value: String) =
        ProtoField(number, 2, bytes = value.encodeToByteArray())

    private fun message(number: Int, fields: List<ProtoField>) =
        ProtoField(number, 2, bytes = fields.encodeProto())

    companion object {
        const val SVC = 55074
        private const val MT_MANAGE = 15
        private const val MT_MANAGE_RESPONSE = 16
        private const val MT_GET_COOKIES = 11
        private const val MT_SET_COOKIES = 9
        private const val ACTION_CREATE = 1
        private const val ACTION_DELETE = 2
        private const val ACTION_LIST = 3
        private const val ACTION_UPDATE = 4
        private const val ACTION_OPEN = 5
        private const val ACTION_DEV_MODE_STATUS = 6
        private const val PREFIX = "dev_mode_web_app_"
        private const val SETTING = "partner_app_settings"
        private const val DEVELOPER_MODE = "developer_mode"
        private const val DISPLAY_CONFIGS = 3
        private const val MAX_APPS = 20
    }
}
