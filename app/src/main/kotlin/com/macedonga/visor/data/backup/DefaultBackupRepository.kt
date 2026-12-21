package com.macedonga.visor.data.backup

import android.content.Context
import android.net.Uri
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.band.BandRecord
import com.macedonga.visor.data.band.DefaultBandRecordRepository
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.gallery.DefaultImportChoiceRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.pemToPrivateKey
import com.macedonga.visor.data.kit.DefaultNetworkClientRepository
import com.macedonga.visor.data.language.DefaultLanguageRepository
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.notifications.DefaultNotifyAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.pairs.DefaultPairRepository
import com.macedonga.visor.data.phone.DefaultSpotifyRepository
import com.macedonga.visor.data.preferences.DefaultPinRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.data.toolkit.ToolkitStore
import com.macedonga.visor.data.update.DefaultUpdateRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.DefaultDispatcher
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.model.assistant.AuthKind
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.backup.RestoredBackup
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.BroadcastCodec
import com.macedonga.visor.domain.model.media.LiveOverlay
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.settings.VOICE_KEY
import com.macedonga.visor.domain.model.settings.same
import com.macedonga.visor.domain.repository.backup.BackupRepository
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.kit.protocol.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Every setting in one file and back. Keys and credentials stay out unless explicitly encrypted with a passphrase. */
@Singleton
class DefaultBackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val control: ConnectionControl,
    private val settings: DefaultGlassesSettingsRepository,
    private val connection: DefaultGlassesRepository,
    private val assistant: DefaultAssistantConfigRepository,
    private val chatGpt: DefaultChatGptRepository,
    private val notify: DefaultNotifyChoiceRepository,
    private val apps: DefaultNotifyAppRepository,
    private val import: DefaultImportChoiceRepository,
    private val albums: DefaultAlbumRepository,
    private val live: DefaultLiveSettingsRepository,
    private val pins: DefaultPinRepository,
    private val mcp: DefaultMcpServerRepository,
    private val languages: DefaultLanguageRepository,
    private val updates: DefaultUpdateRepository,
    private val identities: DefaultOwnedPairsRepository,
    private val metaLogin: DefaultLoginRepository,
    private val bands: DefaultBandRecordRepository,
    private val toolkit: ToolkitStore,
    private val spotify: DefaultSpotifyRepository,
    private val developer: DefaultDeveloperRepository,
    private val networkClients: DefaultNetworkClientRepository,
    private val pairs: DefaultPairRepository,
    private val stores: Stores,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @param:DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val backupCrypto: BackupCrypto,
) : BackupRepository {
    private val savedAt = stores.part(Shelf.SETTINGS, "backup_saved_at", 0L)
    private val scope = scopes.main("Backups")

    override val last: StateFlow<Long?> = savedAt.field { at -> at.takeIf { it > 0 } }

    private val _restoring = MutableStateFlow<Pair<Int, Int>?>(null)

    override val restoring: StateFlow<Pair<Int, Int>?> = _restoring.asStateFlow()

    private val _restored = MutableStateFlow<Result<RestoredBackup>?>(null)

    override val restored: StateFlow<Result<RestoredBackup>?> = _restored.asStateFlow()

    suspend fun build(includeKeys: Boolean = false): JsonObject {
        val state = settings.state.value
        val glasses = LinkedHashMap<String, String>()
        for ((key, value) in state.stored) {
            val info = settings.catalogue[key] ?: continue
            if (info.writable && state.changed(key, info)) glasses[key] = value
        }
        val a = assistant.config.value
        val l = live.settings.value
        // The speech service's and Live AI's keys stay out unless explicitly encrypted, like the model's.
        val assistantJson = AssistantJson(
            enabled = a.enabled,
            provider = a.provider.name,
            model = a.model,
            linesModel = a.linesModel,
            baseUrl = a.baseUrl,
            webSearch = a.webSearch,
            audioInput = a.audioInput,
            vision = a.vision,
            alwaysPhoto = a.alwaysPhoto,
            voicePhotos = a.voicePhotos,
            glassesVoice = JsonPrimitive(a.tts == TtsPath.GLASSES),
            quietAfterActions = a.quietAfterActions,
            speechLanguage = a.speechLanguage,
            instructions = a.instructions,
            memoryMinutes = a.memoryMinutes,
            answerWaitSeconds = a.answerWaitSeconds,
            tts = a.tts.name,
            ttsBaseUrl = a.ttsBaseUrl,
            ttsModel = a.ttsModel,
            ttsVoice = a.ttsVoice,
            liveProvider = a.liveProvider?.name.orEmpty(),
            liveBaseUrl = a.liveBaseUrl,
            liveModel = a.liveModel,
            liveVoice = a.liveVoice,
            phraseBaseUrl = a.phraseBaseUrl,
            phraseModel = a.phraseModel,
            apiKey = a.apiKey.takeIf { includeKeys },
            ttsApiKey = a.ttsApiKey.takeIf { includeKeys },
            phraseApiKey = a.phraseApiKey.takeIf { includeKeys },
            chatGpt = a.chatGpt.takeIf { includeKeys },
            slots = if (includeKeys) assistant.exportSlots() else null,
            liveApiKey = a.liveApiKey.takeIf { includeKeys },
            liveSlots = if (includeKeys) assistant.exportLiveSlots() else null,
        )

        // The Wi-Fi password stays out unless explicitly encrypted, like the stream key.
        val liveJson = LiveJson(
            manual = l.manual,
            quality = l.quality.name,
            bitrate = l.bitrate,
            frameRate = l.frameRate,
            overlays = l.overlays.map { it.name },
            replaySeconds = l.replaySeconds,
            listen = l.listen,
            rtmpUrl = l.rtmpUrl,
            rtmpCodec = l.rtmpCodec.name,
            wifi = l.wifi.name,
            glassesHost = l.glassesHost,
            wifiSsid = l.wifiSsid,
            wifiOpen = l.wifiOpen,
            rtmpKey = l.rtmpKey.takeIf { includeKeys },
            wifiPassword = l.wifiPassword.takeIf { includeKeys },
        )

        // The servers without their keys and sign-ins, which stay on this phone, unless explicitly encrypted.
        val integrationsJson = mcp.servers.value.map { s ->
            IntegrationJson(
                id = s.id.takeIf { includeKeys },
                name = s.name,
                url = s.url,
                enabled = s.enabled,
                auth = s.auth.name,
                secret = s.secret.takeIf { includeKeys },
                header = s.header,
                off = s.off.sorted(),
                transport = s.transport.name.takeIf { includeKeys },
                clientId = s.clientId,
                clientSecret = s.clientSecret.takeIf { includeKeys },
                redirect = s.redirect,
                oauth = s.oauth.takeIf { includeKeys },
            )
        }

        val backup = BackupJson(
            visor = 1,
            saved = Instant.now().toString(),
            serial = connection.state.value.target?.serial ?: connection.state.value.buildInfo?.serial
            ?: "",
            read = state.readAt?.let { Instant.ofEpochMilli(it).toString() } ?: "",
            // Unread this run, the glasses' values are not known: their part stays out.
            glasses = glasses.takeIf { state.readAt != null },
            updates = updates.enabled.value,
            assistant = assistantJson,
            notifications = NotificationsJson(
                notify.enabled.value,
                notify.onlyLocked.value,
                apps.muted.value.sorted()
            ),
            import = import.mode.value.name,
            albums = AlbumsJson(albums.photos.value, albums.videos.value, albums.together.value),
            live = liveJson,
            pins = pins.ids.value,
            integrations = integrationsJson,
            credentials = if (includeKeys) buildCredentials() else null,
        )
        return VisorJson.encodeToJsonElement(backup).jsonObject
    }

    private suspend fun buildCredentials(): CredentialsJson {
        val b64 = Base64.getEncoder()
        val clients = networkClients.all.value
        return CredentialsJson(
            identities = identities.all().map { bundle ->
                IdentityJson(
                    privateKeyPem = b64.encodeToString(bundle.privateKeyPem),
                    glassesAddress = bundle.glassesAddress,
                    serial = bundle.serial,
                    createdAt = bundle.createdAt,
                    provenance = bundle.provenance,
                    state = bundle.state,
                    devicePublicKey = bundle.devicePublicKey?.let { b64.encodeToString(it) },
                )
            },
            currentSerial = identities.currentSerial(),
            metaLogin = metaLogin.exportLogin()
                ?.let { (frla, deviceId) -> MetaLoginJson(frla, deviceId) },
            bands = bands.all.value.map { band ->
                BandKeyJson(
                    serial = band.serial,
                    address = band.address,
                    glasses = band.glasses.orEmpty(),
                    publicKey = band.publicKey?.let { b64.encodeToString(it) }.orEmpty(),
                    key = band.key?.let { b64.encodeToString(it) }.orEmpty(),
                )
            }.takeIf { it.isNotEmpty() },
            toolkit = toolkit.exportState(),
            chatGptPlan = chatGpt.exportState(),
            spotify = SpotifyJson(
                spotify.clientId,
                spotify.clientSecret
            ).takeIf { spotify.clientId.isNotEmpty() || spotify.clientSecret.isNotEmpty() },
            developer = DeveloperJson(
                developer.on.value,
                developer.token.value,
                developer.tokenRequired.value
            ),
            networkClients = NetworkClientsJson(
                on = networkClients.on.value,
                lan = networkClients.lan.value,
                clients = clients.map { c ->
                    NetworkClientJson(
                        c.name,
                        c.tokenHash,
                        c.scopes.map { it.id },
                        c.webhook.orEmpty(),
                        c.topics
                    )
                },
            ).takeIf { networkClients.on.value || networkClients.lan.value || clients.isNotEmpty() },
        )
    }

    override suspend fun save(uri: String) = withContext(ioDispatcher) {
        (context.contentResolver.openOutputStream(Uri.parse(uri), "wt") ?: error("no stream")).use {
            it.write(
                PRETTY.encodeToString(build(includeKeys = false)).toByteArray()
            )
        }
        val now = System.currentTimeMillis()
        savedAt.update { now }
    }

    override suspend fun saveEncrypted(uri: String, passphrase: CharArray) {
        try {
            val payload = withContext(ioDispatcher) { build(includeKeys = true) }
            val envelope =
                withContext(defaultDispatcher) { backupCrypto.encrypt(payload, passphrase) }
            withContext(ioDispatcher) {
                (context.contentResolver.openOutputStream(Uri.parse(uri), "wt")
                    ?: error("no stream")).use {
                    it.write(PRETTY.encodeToString(envelope).toByteArray())
                }
                val now = System.currentTimeMillis()
                savedAt.update { now }
            }
            log.add("Backup: saved encrypted backup with keys")
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override suspend fun read(uri: String): BackupFile? = withContext(ioDispatcher) {
        val text = (context.contentResolver.openInputStream(Uri.parse(uri))
            ?: error("no stream")).use { it.readBytes().decodeToString() }
        val json = VisorJson.decodeFromString<JsonObject>(tidy(text))
        if ("visor" !in json) return@withContext null
        if (backupCrypto.isEncrypted(json)) {
            val savedAt = runCatching {
                Instant.parse(json.getValue("saved").jsonPrimitive.content).toEpochMilli()
            }.getOrNull()
            BackupFile.Encrypted(json, savedAt)
        } else {
            BackupFile.Plain(json)
        }
    }

    override suspend fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject =
        withContext(defaultDispatcher) {
            try {
                backupCrypto.decrypt(envelope, passphrase)
            } finally {
                passphrase.fill('\u0000')
            }
        }

    override fun startRestore(backup: JsonObject, encrypted: Boolean) {
        if (!_restoring.compareAndSet(null, 0 to 0)) return
        _restored.value = null
        scope.launch {
            try {
                _restored.value = Result.success(restore(backup, encrypted))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _restored.value = Result.failure(error)
            } finally {
                _restoring.value = null
            }
        }
    }

    /** Puts Visor's part back at once, and the glasses' part one write at a time; the glasses' part needs them connected. */
    private suspend fun restore(backup: JsonObject, encrypted: Boolean): RestoredBackup {
        val file = BackupJson.from(backup)
        file.assistant?.let { o ->
            assistant.update {
                it.copy(
                    enabled = o.enabled ?: it.enabled,
                    provider = Provider.entries.firstOrNull { p -> p.name == o.provider }
                        ?: it.provider,
                    apiKey = o.apiKey?.takeIf { encrypted } ?: it.apiKey,
                    model = o.model ?: it.model,
                    linesModel = o.linesModel ?: it.linesModel,
                    baseUrl = o.baseUrl ?: it.baseUrl,
                    webSearch = o.webSearch ?: it.webSearch,
                    audioInput = o.audioInput ?: it.audioInput,
                    vision = o.vision ?: it.vision,
                    alwaysPhoto = o.alwaysPhoto ?: it.alwaysPhoto,
                    voicePhotos = o.voicePhotos ?: it.voicePhotos,
                    // Older backups carry only the glassesVoice boolean.
                    tts = TtsPath.entries.firstOrNull { p -> p.name == o.tts }
                        ?: o.glassesVoice?.let { v -> if (checkNotNull(LooseBoolean.read(v.content)) { "glassesVoice is $v" }) TtsPath.GLASSES else TtsPath.PHONE }
                        ?: it.tts,
                    ttsBaseUrl = o.ttsBaseUrl ?: it.ttsBaseUrl,
                    ttsApiKey = o.ttsApiKey?.takeIf { encrypted } ?: it.ttsApiKey,
                    ttsModel = o.ttsModel ?: it.ttsModel,
                    ttsVoice = o.ttsVoice ?: it.ttsVoice,
                    phraseBaseUrl = o.phraseBaseUrl ?: it.phraseBaseUrl,
                    phraseApiKey = o.phraseApiKey?.takeIf { encrypted } ?: it.phraseApiKey,
                    phraseModel = o.phraseModel ?: it.phraseModel,
                    quietAfterActions = o.quietAfterActions ?: it.quietAfterActions,
                    speechLanguage = o.speechLanguage ?: it.speechLanguage,
                    instructions = o.instructions ?: it.instructions,
                    memoryMinutes = o.memoryMinutes ?: it.memoryMinutes,
                    answerWaitSeconds = o.answerWaitSeconds ?: it.answerWaitSeconds,
                    chatGpt = o.chatGpt?.takeIf { encrypted } ?: it.chatGpt,
                    liveProvider = if (o.liveProvider != null) Provider.entries.firstOrNull { p -> p.name == o.liveProvider && p.live } else it.liveProvider,
                    liveApiKey = o.liveApiKey?.takeIf { encrypted } ?: it.liveApiKey,
                    liveBaseUrl = o.liveBaseUrl ?: it.liveBaseUrl,
                    liveModel = o.liveModel ?: it.liveModel,
                    liveVoice = o.liveVoice ?: it.liveVoice,
                )
            }
            if (encrypted) {
                o.slots?.let(assistant::importSlots)
                o.liveSlots?.let(assistant::importLiveSlots)
            }
        }
        for (o in file.integrations.orEmpty()) {
            val url = o.url?.takeIf { it.isNotBlank() } ?: continue
            val existing = mcp.servers.value.firstOrNull { it.url == url }
            if (existing != null && !encrypted) continue
            val name = o.name.orEmpty().ifBlank { url }
            val enabled = o.enabled ?: true
            val auth = AuthKind.entries.firstOrNull { it.name == o.auth } ?: AuthKind.NONE
            val header = o.header.orEmpty()
            val off = o.off.orEmpty().toSet()
            val clientId = o.clientId.orEmpty()
            val redirect = o.redirect.orEmpty()
            if (!encrypted) {
                mcp.add(
                    McpServer(
                        name = name,
                        url = url,
                        enabled = enabled,
                        auth = auth,
                        header = header,
                        off = off,
                        clientId = clientId,
                        redirect = redirect
                    )
                )
            } else {
                val secret = o.secret.orEmpty()
                val transport =
                    Transport.entries.firstOrNull { it.name == o.transport } ?: Transport.AUTO
                val clientSecret = o.clientSecret.orEmpty()
                val oauth = o.oauth
                if (existing != null) {
                    mcp.update(existing.id) { cur ->
                        cur.copy(
                            name = name,
                            enabled = enabled,
                            auth = auth,
                            secret = secret,
                            header = header,
                            off = off,
                            transport = transport,
                            clientId = clientId,
                            clientSecret = clientSecret,
                            redirect = redirect,
                            oauth = if (auth == AuthKind.OAUTH) (oauth ?: cur.oauth) else oauth,
                        )
                    }
                } else {
                    mcp.add(
                        McpServer(
                            id = o.id.orEmpty().ifBlank { UUID.randomUUID().toString() },
                            name = name,
                            url = url,
                            enabled = enabled,
                            auth = auth,
                            secret = secret,
                            header = header,
                            off = off,
                            transport = transport,
                            clientId = clientId,
                            clientSecret = clientSecret,
                            redirect = redirect,
                            oauth = oauth,
                        ),
                    )
                }
            }
        }
        file.notifications?.let { o ->
            notify.set(o.enabled ?: true)
            notify.setOnlyLocked(o.onlyLocked ?: false)
            o.muted?.let { apps.restore(it.toSet()) }
        }
        AutoImport.entries.firstOrNull { it.name == file.import }?.let(import::set)
        file.albums?.let { o ->
            o.photos?.takeIf { it.isNotEmpty() }?.let(albums::setPhotos)
            o.videos?.takeIf { it.isNotEmpty() }?.let(albums::setVideos)
            o.together?.let(albums::setTogether)
        }
        file.live?.let { o ->
            live.update {
                it.copy(
                    manual = o.manual ?: it.manual,
                    quality = StreamQuality.entries.firstOrNull { q -> q.name == o.quality }
                        ?: it.quality,
                    bitrate = o.bitrate ?: it.bitrate,
                    frameRate = o.frameRate ?: it.frameRate,
                    overlays = o.overlays?.let { names ->
                        names.mapNotNull { n -> LiveOverlay.entries.firstOrNull { v -> v.name == n } }
                            .toSet()
                    } ?: it.overlays,
                    replaySeconds = o.replaySeconds ?: it.replaySeconds,
                    listen = o.listen ?: it.listen,
                    rtmpUrl = o.rtmpUrl ?: it.rtmpUrl,
                    rtmpKey = o.rtmpKey?.takeIf { encrypted } ?: it.rtmpKey,
                    rtmpCodec = BroadcastCodec.entries.firstOrNull { c -> c.name == o.rtmpCodec }
                        ?: it.rtmpCodec,
                    // Older backups carry only the glassesHost boolean.
                    wifi = LiveWifi.entries.firstOrNull { w -> w.name == o.wifi }
                        ?: o.glassesHost?.let { host -> if (host) LiveWifi.GLASSES else LiveWifi.DIRECT }
                        ?: it.wifi,
                    wifiSsid = o.wifiSsid ?: it.wifiSsid,
                    wifiPassword = o.wifiPassword?.takeIf { encrypted } ?: it.wifiPassword,
                    wifiOpen = o.wifiOpen ?: it.wifiOpen,
                )
            }
        }
        file.pins?.let(pins::set)
        file.updates?.let { if (it != updates.enabled.value) updates.setEnabled(it) }

        // Only decrypted backups may restore keys and accounts; plaintext files never overwrite credentials.
        val (identitiesRestored, activeIdentityChanged) = if (encrypted) {
            restoreCredentials(file.credentials)
        } else {
            0 to false
        }

        val glasses = file.glasses
        var notWritten = 0
        var voiceChecked = true
        if (glasses != null) {
            // The voice last: a phone that cannot speak it, or glasses that keep theirs, stop the restore with a reason.
            val keys =
                glasses.keys.filter { glasses[it] != null && settings.catalogue[it]?.writable == true }
                    .sortedBy { it == VOICE_KEY }
            for ((i, key) in keys.withIndex()) {
                _restoring.value = i to keys.size
                // Away, nothing more reaches the glasses.
                if (connection.state.value.link != LinkState.READY) {
                    notWritten += keys.size - i
                    break
                }
                val want = glasses.getValue(key) ?: continue
                if ((settings.catalogue[key]?.kind).same(settings.value(key), want)) continue
                if (key == VOICE_KEY) {
                    voiceChecked = languages.checkPhone(want)
                    languages.switchVoice(want)
                } else {
                    if (!settings.write(key, want)) notWritten++
                    delay(WRITE_GAP_MS)
                }
            }
            _restoring.value = keys.size to keys.size
        }

        // Start or reload the glasses session after restoring identities so the new keys take effect without dropping an unchanged live link mid-write.
        if (identitiesRestored > 0) {
            val chosen =
                withContext(ioDispatcher) { runSuspendCatching { identities.chosen() }.getOrNull() }
            if (chosen != null && (!connection.running.value || connection.state.value.link != LinkState.READY || activeIdentityChanged)) {
                control.reload(
                    GlassesTarget(
                        GlassesLink.Bluetooth(chosen.glassesAddress),
                        chosen.serial
                    )
                )
            }
        }

        // Restored is only what will still be there after a restart.
        stores.flush()
        return RestoredBackup(
            notWritten,
            voiceChecked,
            credentialsRestored = encrypted,
            identitiesRestored = identitiesRestored
        )
    }

    /** Restores keystore-sealed identities, logins, bands, toolkit keys and app tokens; returns (identities restored, active key changed). */
    private suspend fun restoreCredentials(creds: CredentialsJson?): Pair<Int, Boolean> =
        withContext(ioDispatcher) {
            if (creds == null) return@withContext 0 to false
            val b64 = Base64.getDecoder()

            val beforeSerial = connection.state.value.target?.serial
                ?: runSuspendCatching { identities.currentSerial() }.getOrNull()
            val beforeBundle =
                beforeSerial?.let { s -> runSuspendCatching { identities.load(s) }.getOrNull() }

            val parsedBundles = mutableListOf<IdentityBundle>()
            for (o in creds.identities.orEmpty()) {
                val serial = o.serial?.takeIf { it.isNotBlank() } ?: continue
                val address = o.glassesAddress?.takeIf { it.isNotBlank() } ?: continue
                val pemB64 = o.privateKeyPem?.takeIf { it.isNotBlank() } ?: continue
                // A damaged entry is skipped, not the whole restore: Visor's own settings are already back by now.
                val pem = runCatching { b64.decode(pemB64).also(ByteArray::pemToPrivateKey) }
                    .onFailure { log.add("Backup: skipped the key for $serial, it does not read: ${it.message}") }
                    .getOrNull() ?: continue
                val deviceKey = o.devicePublicKey?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { b64.decode(it) }.getOrNull() }
                parsedBundles += IdentityBundle(
                    privateKeyPem = pem,
                    glassesAddress = address,
                    serial = serial,
                    createdAt = o.createdAt.orEmpty(),
                    provenance = o.provenance.orEmpty(),
                    state = o.state.orEmpty(),
                    devicePublicKey = deviceKey,
                )
            }
            if (parsedBundles.isNotEmpty()) {
                identities.importAll(parsedBundles, creds.currentSerial?.takeIf { it.isNotBlank() })
                pairs.refresh()
            }
            val afterBundle = runSuspendCatching { identities.chosen() }.getOrNull()
            val activeChanged =
                parsedBundles.isNotEmpty() && (beforeBundle == null || beforeBundle != afterBundle)

            creds.metaLogin?.let { m ->
                if (!m.frla.isNullOrBlank()) metaLogin.restoreLogin(
                    m.frla,
                    m.deviceId?.takeIf { it.isNotBlank() })
            }

            for (o in creds.bands.orEmpty()) {
                val serial = o.serial?.takeIf { it.isNotBlank() } ?: continue
                val address = o.address?.takeIf { it.isNotBlank() } ?: continue
                // Skipped when damaged, as a pair is: what comes after it in the backup still comes back.
                val band = runCatching {
                    BandRecord(
                        serial = serial,
                        address = address,
                        publicKey = o.publicKey?.takeIf { it.isNotBlank() }?.let { b64.decode(it) },
                        glasses = o.glasses?.takeIf { it.isNotBlank() },
                        key = o.key?.takeIf { it.isNotBlank() }?.let { b64.decode(it) },
                    )
                }.onFailure { log.add("Backup: skipped the band $serial, its key does not read: ${it.message}") }
                    .getOrNull() ?: continue
                bands.save(band)
            }

            creds.toolkit?.let { t ->
                // Without it the toolkit is set up again; what comes after it still comes back.
                runCatching { toolkit.importState(t) }.onFailure { log.add("Backup: skipped the toolkit, its key does not read: ${it.message}") }
            }
            creds.chatGptPlan?.let(chatGpt::importState)

            creds.spotify?.let { s ->
                s.clientId?.let { spotify.clientId = it }
                s.clientSecret?.let { spotify.clientSecret = it }
            }

            creds.developer?.let { d ->
                d.token?.takeIf { it.isNotBlank() }?.let(developer::restoreToken)
                d.tokenRequired?.let(developer::requireToken)
                d.on?.let(developer::set)
            }

            creds.networkClients?.let { n ->
                val clients = n.clients.orEmpty().mapNotNull { c ->
                    val name = c.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val hash = c.hash?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    NetworkClient(
                        name,
                        c.scopes.orEmpty().mapTo(LinkedHashSet(), ::Scope),
                        hash,
                        c.webhook?.ifEmpty { null },
                        c.topics.orEmpty()
                    )
                }
                networkClients.restore(n.on ?: false, n.lan ?: false, clients)
            }

            log.add("Backup: restored credentials (${parsedBundles.size} pairs)")
            parsedBundles.size to activeChanged
        }

    private companion object {
        const val WRITE_GAP_MS = 250L

        /** For a file people open. */
        val PRETTY = Json(VisorJson) {
            prettyPrint = true
            prettyPrintIndent = "  "
        }

        /**
         * [text] up to the end of its object, in JSON that [VisorJson] takes. People edit these files, and older versions also
         * took a byte order mark, 'single' quotes and anything after the end.
         */
        fun tidy(text: String): String {
            val out = StringBuilder(text.length)
            var quote: Char? = null
            var depth = 0
            var i = if (text.startsWith('\uFEFF')) 1 else 0
            while (i < text.length) {
                val c = text[i]
                val comment = if (quote != null) null else COMMENTS.firstOrNull { (start, _) ->
                    text.startsWith(
                        start,
                        i
                    )
                }
                when {
                    comment != null -> {
                        val end = text.indexOf(comment.second, i + comment.first.length)
                        i = if (end < 0) text.length else end + comment.second.length
                        continue
                    }

                    quote != null && c == '\\' && i + 1 < text.length -> {
                        i++
                        if (text[i] != '\'') out.append(c)
                        out.append(text[i])
                    }

                    c == quote -> {
                        quote = null
                        out.append('"')
                    }

                    quote != null -> if (c == '"') out.append("\\\"") else out.append(c)
                    c == '"' || c == '\'' -> {
                        quote = c
                        out.append('"')
                    }

                    else -> {
                        out.append(c)
                        if (c == '{' || c == '[') depth++
                        if ((c == '}' || c == ']') && --depth == 0) break
                    }
                }
                i++
            }
            return out.toString()
        }

        /** How a comment starts, and what ends it. */
        val COMMENTS = listOf("//" to "\n", "#" to "\n", "/*" to "*/")
    }
}
