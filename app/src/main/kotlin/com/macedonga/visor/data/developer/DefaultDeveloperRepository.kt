package com.macedonga.visor.data.developer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import com.macedonga.visor.R
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.connection.Shutter
import com.macedonga.visor.data.glasses.connection.VideoKind
import com.macedonga.visor.data.kit.DefaultKitGrantRepository
import com.macedonga.visor.data.kit.DefaultNetworkClientRepository
import com.macedonga.visor.data.kit.DefaultWebAppGrantRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.CameraState
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.repository.apps.DeveloperRepository
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.kit.protocol.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Meta's Robusta demo switch: with it on, the glasses take a photo for the phone. */
const val ROBUSTA = "wearables_robusta.demo_enabled"

/**
 * Developer mode: other apps work the glasses' camera and import through the intents in its companion and hear of each capture,
 * and the VDK's adb socket opens. The glasses take a photo for the phone only with Meta's Robusta demo switch on, so
 * the mode turns it on and, when it ends, off. Voice photos and VDK apps holding the camera scope need the same
 * switch, so it stays on while any of them wants it.
 */
@Singleton
class DefaultDeveloperRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val components: AppComponents,
    private val control: ConnectionControl,
    private val connection: DefaultGlassesRepository,
    private val config: DefaultGlassesConfigRepository,
    private val media: DefaultMediaImportRepository,
    private val shutter: Shutter,
    private val log: DefaultEventLogRepository,
    private val assistant: DefaultAssistantConfigRepository,
    private val kitGrants: DefaultKitGrantRepository,
    private val networkClients: DefaultNetworkClientRepository,
    private val webApps: DefaultWebAppGrantRepository,
    stores: Stores,
    scopes: CoroutineScopes,
) : DeveloperRepository, SessionWatcher {
    private val saved = stores.part(Shelf.SECRETS, "developer", Mode())
    override val on: StateFlow<Boolean> = saved.field { it.on }

    /** What an app shows to get Live frames, and to send actions while [tokenRequired]. */
    override val token: StateFlow<String> = saved.field { it.token }
    override val tokenRequired: StateFlow<Boolean> = saved.field { it.tokenRequired }

    /** Where the intents run: they outlive the receiver and the activity that took them. */
    val scope = scopes.default("DeveloperMode")

    // Imports already said to have failed, until the next import starts.
    private val failed = Collections.synchronizedSet(HashSet<String>())

    // The video shortcut reads Stop recording.
    @Volatile
    private var stopShown = false

    init {
        if (token.value.isEmpty()) newToken()
        open(on.value)
    }

    override fun set(on: Boolean) {
        saved.update { it.copy(on = on) }
        open(on)
    }

    override fun requireToken(required: Boolean) =
        saved.update { it.copy(tokenRequired = required) }

    override fun renewToken() {
        newToken()
        log.add("Developer mode: a new token")
        // The launcher's shortcuts carry it.
        if (on.value) open(true)
    }

    /** Restores a saved developer token from an encrypted backup. */
    fun restoreToken(value: String) {
        if (value.isBlank()) return
        saved.update { it.copy(token = value) }
        if (on.value) open(true)
    }

    /** Whether [given] is the token. */
    fun holds(given: String?): Boolean =
        given != null && MessageDigest.isEqual(given.toByteArray(), token.value.toByteArray())

    private fun newToken() {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        saved.update {
            it.copy(
                token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            )
        }
    }

    @Serializable
    private data class Mode(
        val on: Boolean = false,
        val token: String = "",
        val tokenRequired: Boolean = false
    )

    /** The intents and the frames reach Visor, and the launcher offers the shutter, only while the mode is on. */
    private fun open(on: Boolean) {
        val state =
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        for (component in components.developerOnly) {
            context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
        val shortcuts = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            if (!on) {
                shortcuts.removeDynamicShortcuts(SHORTCUTS)
                shortcuts.disableShortcuts(SHORTCUTS)
                return@runCatching
            }
            shortcuts.enableShortcuts(SHORTCUTS)
            shortcuts.addDynamicShortcuts(
                listOf(
                    shortcut(
                        PHOTO,
                        R.string.shutter_take_photo,
                        R.mipmap.ic_shortcut_photo,
                        TAKE_PHOTO
                    ),
                    videoShortcut(),
                ),
            )
        }
    }

    /** The video shortcut toggles: it says Stop recording while a video runs. */
    private fun videoShortcut(): ShortcutInfo {
        stopShown = connection.state.value.deviceState?.camera == CameraState.CaptureVideoStarted
        val label = if (stopShown) R.string.live_stop_recording else R.string.shutter_record_video
        return shortcut(VIDEO, label, R.mipmap.ic_shortcut_video, TOGGLE_VIDEO)
    }

    private fun shortcut(id: String, label: Int, icon: Int, action: String) =
        ShortcutInfo.Builder(context, id)
            .setShortLabel(context.getString(label))
            .setIcon(Icon.createWithResource(context, icon))
            .setIntent(
                components.developerIntent(action).putExtra(EXTRA_TOKEN, token.value)
            )
            .build()

    /** Do what [intent] asks, waking the connection first when the glasses are not there yet. */
    suspend fun handle(intent: Intent) {
        val action = intent.action ?: return
        if (!on.value || action !in ACTIONS) return
        if (tokenRequired.value && !holds(intent.getStringExtra(EXTRA_TOKEN))) {
            log.add("Developer mode: ignored ${action.substringAfterLast('.')} without the token")
            return
        }
        if (connection.state.value.link != LinkState.READY) {
            runCatching { control.reconnect() }
            withTimeoutOrNull(WAKE_MS) { connection.state.first { it.link == LinkState.READY } }
        }
        val kind = VideoKind.of(intent.getStringExtra(EXTRA_CAPTURE_TYPE))
        when (action) {
            TAKE_PHOTO -> shutter.photo()
            START_VIDEO -> shutter.video(kind)
            STOP_VIDEO -> shutter.stop()
            TOGGLE_VIDEO -> shutter.toggle(kind)
            IMPORT_MEDIA -> import(intent.getStringExtra(EXTRA_ID) ?: return)
        }
    }

    private suspend fun import(id: String) {
        val listed = media.captures.value.firstOrNull { it.handle == id } ?: run {
            // Just connected, or just taken: the list may not have it yet.
            media.refresh()
            withTimeoutOrNull(LIST_MS) {
                media.captures.map { list -> list.firstOrNull { it.handle == id } }
                    .first { it != null }
            }
        }
        val kept = media.index.entries.value[id]
        // Already here: say where again.
        if (kept != null && listed?.isNew != true) return newMedia(kept)
        if (listed == null || !listed.isMedia) return tell(
            IMPORT_FAILED,
            EXTRA_ID to id,
            EXTRA_REASON to NOT_FOUND
        )
        failed -= id
        log.add("Developer mode: importing ${id.take(8)}")
        media.import(listOf(listed))
    }

    /**
     * For the glasses' service: puts the demo switch where the mode wants it each time the glasses connect or the mode
     * changes, and while the mode is on, broadcasts the events its companion lists.
     */
    override fun start(scope: CoroutineScope) {
        scope.launch {
            var upAt = 0L
            val ready = connection.state.map { it.link == LinkState.READY }.distinctUntilChanged()
                .onEach { if (it) upAt = SystemClock.elapsedRealtime() }
            val photos = assistant.config.map { it.voicePhotos }.distinctUntilChanged()
            // Apps, computers and web apps alike: a phone-asked photo needs the switch for each of them.
            val kitCamera =
                combine(kitGrants.all, networkClients.all, webApps.grants) { apps, clients, web ->
                    apps.keys.any { Scope.CAMERA in kitGrants.scopesOf(it) } || clients.any { Scope.CAMERA in it.scopes } ||
                            web.values.any { Scope.CAMERA in it }
                }.distinctUntilChanged()
            combine(
                ready,
                on,
                photos,
                kitCamera
            ) { ready, on, photos, kit -> (on || photos || kit).takeIf { ready } }.collectLatest { on ->
                on ?: return@collectLatest
                // A link just up settles first; the configuration comes in a bug report.
                delay(upAt + SETTLE_MS - SystemClock.elapsedRealtime())
                keepSwitch(on)
            }
        }
        scope.launch {
            var was: CameraState? = null
            connection.state.map { it.deviceState?.camera }.distinctUntilChanged().collect { camera ->
                val event = when {
                    camera == CameraState.CaptureVideoStarted -> VIDEO_STARTED.takeIf { was != CameraState.CaptureVideoStarted }
                    // No state at all is a link gone, not a video ended.
                    was == CameraState.CaptureVideoStarted && camera != null -> VIDEO_STOPPED
                    else -> null
                }
                if (camera != null) was = camera
                if (camera != null && on.value && (camera == CameraState.CaptureVideoStarted) != stopShown) {
                    runCatching {
                        context.getSystemService(ShortcutManager::class.java)
                            ?.updateShortcuts(listOf(videoShortcut()))
                    }
                }
                if (event != null && on.value) tell(
                    event,
                    EXTRA_TIME to System.currentTimeMillis()
                )
            }
        }
        scope.launch {
            val told = HashSet<String>()
            combine(media.captures, on) { list, on -> list.takeIf { on } }.collect { list ->
                for (c in list ?: return@collect) {
                    if (!c.isNew || !c.isMedia || !told.add(c.handle)) continue
                    tell(
                        MEDIA_AVAILABLE,
                        EXTRA_ID to c.handle,
                        EXTRA_TYPE to word(c.type),
                        EXTRA_TIME to (c.takenAtMillis ?: 0L),
                        EXTRA_SIZE to (c.main?.size ?: 0L),
                    )
                }
            }
        }
        scope.launch {
            val shown = HashMap<String, Int>()
            combine(
                media.transfers,
                on
            ) { transfers, on -> transfers.takeIf { on } }.collect { transfers ->
                for (t in transfers ?: return@collect) {
                    // The photo or the video itself; the pieces that come with it are small.
                    val capture =
                        media.captures.value.firstOrNull { it.main?.id == t.uuid } ?: continue
                    val percent = if (t.size > 0) (t.received * 100 / t.size).toInt() else 0
                    val before = shown.put(capture.handle, percent)
                    if (before == percent) continue
                    tell(
                        IMPORT_PROGRESS,
                        EXTRA_ID to capture.handle,
                        EXTRA_RECEIVED to t.received,
                        EXTRA_SIZE to t.size,
                        EXTRA_PERCENT to percent,
                        // Every step would fill the log: a line each quarter.
                        logged = before == null || before / 25 != percent / 25,
                    )
                }
            }
        }
        scope.launch {
            media.imported.collect { handle ->
                if (on.value) media.index.entries.value[handle]?.let(
                    ::newMedia
                )
            }
        }
        scope.launch {
            combine(media.problem, on) { problem, on -> problem.takeIf { on } }.collect { problem ->
                // Each import starts without a problem: what fails in it is new.
                if (problem == null) return@collect failed.clear()
                for (handle in problem.handles) {
                    if (failed.add(handle)) tell(
                        IMPORT_FAILED,
                        EXTRA_ID to handle,
                        EXTRA_REASON to problem.kind.name
                    )
                }
            }
        }
    }

    private fun newMedia(kept: Kept) = tell(
        NEW_MEDIA,
        EXTRA_ID to kept.handle,
        EXTRA_TYPE to word(kept.type),
        EXTRA_TIME to kept.takenAt,
        EXTRA_URI to kept.uri,
        EXTRA_PATH to pathOf(Uri.parse(kept.uri)),
    )

    /** Broadcast [event] with [extras] (strings, longs and ints; nulls are left out), and say so in the log. */
    private fun tell(event: String, vararg extras: Pair<String, Any?>, logged: Boolean = true) {
        val intent = Intent(event)
        for ((key, value) in extras) {
            when (value) {
                is String -> intent.putExtra(key, value)
                is Long -> intent.putExtra(key, value)
                is Int -> intent.putExtra(key, value)
            }
        }
        context.sendBroadcast(intent)
        if (logged) log.add("Developer mode: sent ${event.substringAfterLast('.')} " + extras.filter { it.second != null }
            .joinToString(" ") { (k, v) -> "$k=$v" })
    }

    private fun word(type: CaptureType) = type.name.lowercase()

    /** The file behind a gallery item, for apps that want a path rather than a content URI. */
    @Suppress("DEPRECATION")
    private fun pathOf(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
    }.getOrNull()

    private suspend fun keepSwitch(on: Boolean) {
        if (config.state.value.params.isEmpty()) {
            // A switch Visor never read, it never turned on.
            if (!on) return
            if (!config.readOnce(READ_MS) { log.add("Developer mode: reading the glasses' configuration once") }) return
        }
        val state = config.state.first { it.busy == null }
        if (ROBUSTA !in state.params || state.isOn(ROBUSTA) == on) return
        log.add(if (on) "Developer mode: letting the glasses take photos for the phone" else "Developer mode: the glasses no longer take photos for the phone")
        config.apply(mapOf(ROBUSTA to McValue.Bool(on)))
        withTimeoutOrNull(WRITE_MS) { config.state.first { s -> s.busy == null && s.values[ROBUSTA] == McValue.Bool(on) } }
            ?: log.add("Developer mode: the glasses did not take the change: ${config.state.value.note?.why.orEmpty()}")
    }

    companion object {
        private const val PHOTO = "shutter_photo"
        private const val VIDEO = "shutter_video"
        private val SHORTCUTS = listOf(PHOTO, VIDEO)
        private const val NOT_FOUND = "NOT_FOUND"
        private const val WAKE_MS = 20_000L
        private const val LIST_MS = 15_000L
        private const val SETTLE_MS = 20_000L
        private const val READ_MS = 5 * 60_000L
        private const val WRITE_MS = 2 * 60_000L

        /**
         * Visor for other apps, automations and the launcher, while [DefaultDeveloperRepository] is on.
         *
         * In, as a broadcast to [DeveloperReceiver] or an activity start of [DeveloperActivity]: TAKE_PHOTO; START_VIDEO and
         * TOGGLE_VIDEO, both with an optional capture_type video|hyperlapse; STOP_VIDEO; IMPORT_MEDIA with the id a
         * MEDIA_AVAILABLE gave. With the token required, each carries token.
         *
         *     adb shell am broadcast -p com.macedonga.visor -a com.macedonga.visor.action.TAKE_PHOTO
         *     adb shell am broadcast -p com.macedonga.visor -a com.macedonga.visor.action.IMPORT_MEDIA --es id <id>
         *
         * Out, as broadcasts:
         * - MEDIA_AVAILABLE (id, type, time, size): a capture on the glasses this phone does not have yet.
         * - IMPORT_PROGRESS (id, received, size, percent), then NEW_MEDIA (id, type, time, uri, path) once it is in the
         *   gallery, or IMPORT_FAILED (id, reason).
         * - VIDEO_STARTED and VIDEO_STOPPED (time).
         *
         * type is photo, live or video; time is in milliseconds since the epoch, when the capture was taken.
         *
         * Live frames: bind [FrameService] with LIVE_FRAMES and send FRAMES_SUBSCRIBE (token, interval_ms) with a replyTo;
         * FRAMES_FRAME (jpeg, time) comes back while a Live runs, or FRAMES_REFUSED (reason OFF or TOKEN).
         */
        const val TAKE_PHOTO = "com.macedonga.visor.action.TAKE_PHOTO"
        const val START_VIDEO = "com.macedonga.visor.action.START_VIDEO"
        const val STOP_VIDEO = "com.macedonga.visor.action.STOP_VIDEO"
        const val TOGGLE_VIDEO = "com.macedonga.visor.action.TOGGLE_VIDEO"
        const val IMPORT_MEDIA = "com.macedonga.visor.action.IMPORT_MEDIA"
        val ACTIONS = setOf(TAKE_PHOTO, START_VIDEO, STOP_VIDEO, TOGGLE_VIDEO, IMPORT_MEDIA)

        const val MEDIA_AVAILABLE = "com.macedonga.visor.event.MEDIA_AVAILABLE"
        const val IMPORT_PROGRESS = "com.macedonga.visor.event.IMPORT_PROGRESS"
        const val IMPORT_FAILED = "com.macedonga.visor.event.IMPORT_FAILED"
        const val NEW_MEDIA = "com.macedonga.visor.event.NEW_MEDIA"
        const val VIDEO_STARTED = "com.macedonga.visor.event.VIDEO_STARTED"
        const val VIDEO_STOPPED = "com.macedonga.visor.event.VIDEO_STOPPED"

        const val LIVE_FRAMES = "com.macedonga.visor.action.LIVE_FRAMES"
        const val FRAMES_SUBSCRIBE = 1
        const val FRAMES_UNSUBSCRIBE = 2
        const val FRAMES_FRAME = 3
        const val FRAMES_REFUSED = 4

        const val EXTRA_TOKEN = "token"
        const val EXTRA_INTERVAL_MS = "interval_ms"
        const val EXTRA_JPEG = "jpeg"
        const val EXTRA_CAPTURE_TYPE = "capture_type"
        const val EXTRA_ID = "id"
        const val EXTRA_TYPE = "type"
        const val EXTRA_TIME = "time"
        const val EXTRA_SIZE = "size"
        const val EXTRA_RECEIVED = "received"
        const val EXTRA_PERCENT = "percent"
        const val EXTRA_URI = "uri"
        const val EXTRA_PATH = "path"
        const val EXTRA_REASON = "reason"
    }
}
