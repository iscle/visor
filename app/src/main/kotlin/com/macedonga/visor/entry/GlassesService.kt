package com.macedonga.visor.entry

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.assistant.Hearing
import com.macedonga.visor.data.assistant.WakePhrases
import com.macedonga.visor.data.assistant.keepCustomWakePhrase
import com.macedonga.visor.data.assistant.keepMuseWithWakeWord
import com.macedonga.visor.data.band.BandLink
import com.macedonga.visor.data.developer.DeveloperMode
import com.macedonga.visor.data.display.CaptionTranscripts
import com.macedonga.visor.data.features.Features
import com.macedonga.visor.data.features.keepCameraInLine
import com.macedonga.visor.data.features.keepFocusOnWear
import com.macedonga.visor.data.features.keepLandscape
import com.macedonga.visor.data.gallery.ImportChoice
import com.macedonga.visor.data.gallery.importOnItsOwn
import com.macedonga.visor.data.gallery.notePlaces
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.glasses.transport.LeKeeper
import com.macedonga.visor.data.language.keepAssistantConfig
import com.macedonga.visor.data.link.LinkKind
import com.macedonga.visor.data.live.LiveStream
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.maps.Navigation
import com.macedonga.visor.data.media.GlassesConfig
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.data.notifications.PhoneContacts
import com.macedonga.visor.data.outside.Outside
import com.macedonga.visor.data.pairs.Battery
import com.macedonga.visor.data.pairs.FindMy
import com.macedonga.visor.data.phone.PhoneSharing
import com.macedonga.visor.data.reminders.Reminders
import com.macedonga.visor.data.toolkit.ManifestSync
import com.macedonga.visor.di.ApplicationScope
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.util.allows
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The foreground service holding the one session with the glasses. */
@AndroidEntryPoint
class GlassesService : Service() {

    @Inject
    lateinit var connection: GlassesConnection

    @Inject
    @ApplicationScope
    lateinit var lasting: CoroutineScope

    // Injected so it exists from the first link: it registers as the glasses' assistant on READY.
    @Inject
    lateinit var assistant: Assistant

    @Inject
    lateinit var contacts: PhoneContacts

    @Inject
    lateinit var sharing: PhoneSharing

    @Inject
    lateinit var navigation: Navigation

    @Inject
    lateinit var kind: LinkKind

    @Inject
    lateinit var keeper: LeKeeper

    @Inject
    lateinit var media: MediaImport

    @Inject
    lateinit var importChoice: ImportChoice

    @Inject
    lateinit var live: LiveStream

    @Inject
    lateinit var glassesConfig: GlassesConfig

    @Inject
    lateinit var assistantConfig: AssistantConfigStore

    @Inject
    lateinit var log: EventLog

    @Inject
    lateinit var developer: DeveloperMode

    @Inject
    lateinit var glassesSettings: GlassesSettings

    // Injected so the widget and the Quick Settings tile follow the glasses while no screen is open.
    @Inject
    lateinit var outside: Outside

    // Injected so a Display's band is linked while the service runs.
    @Inject
    lateinit var band: BandLink

    // Injected so the glasses get Visor's manifest again whenever they connect holding another.
    @Inject
    lateinit var manifests: ManifestSync

    // Injected so captions started from the glasses are kept while no screen is open.
    @Inject
    lateinit var captionTranscripts: CaptionTranscripts

    // Injected so the battery is noted while no screen is open.
    @Inject
    lateinit var battery: Battery

    // Injected so the place is noted each time the glasses come and go.
    @Inject
    lateinit var findMy: FindMy

    // Injected so a reminder set while the glasses were away goes to them when they come.
    @Inject
    lateinit var reminders: Reminders

    @Inject
    lateinit var features: Features

    @Inject
    lateinit var hearing: Hearing

    @Inject
    lateinit var wakePhrases: WakePhrases

    @Inject
    lateinit var scopes: CoroutineScopes

    // Made once Hilt has injected, in onCreate; cancelled when the service ends.
    private val scope by lazy { scopes.default("GlassesService") }

    private val shade by lazy { SessionNotification(this) }

    private var started = false

    /** The notification collector, held so it can be stopped before anything else is. */
    private var notifications: Job? = null

    /** What the collector last posted, for a later start intent to post again. */
    @Volatile
    private var posted: Notification? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        shade.createChannels()
        running = true
        if (intent?.action == ACTION_STOP_LIVE) {
            live.stop()
            return START_STICKY
        }

        // Without Bluetooth there is no link to hold.
        if (!bluetoothAllowed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val shown = posted ?: shade.searching()
        // With the microphone type too, Android lets the phone's speech recogniser hear the glasses while Visor is in
        // the background (a phone language such as Russian). That type can only be taken while Visor is in front, so
        // from the background the service starts without it, and Visor's screen adds it on its next resume.
        val withMic = allows(Manifest.permission.RECORD_AUDIO)
        try {
            startForeground(
                NOTIFICATION_ID, shown,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or (if (withMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0),
            )
        } catch (e: Exception) {
            if (!withMic) throw e
            startForeground(NOTIFICATION_ID, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
        if (intent?.action == ACTION_HEAR) return START_STICKY

        // One session only: later intents switch pair or retry.
        if (!started) {
            started = true
            connection.start(scope, targetFrom(intent))
            contacts.start(scope)
            sharing.start(scope)
            navigation.start(scope)
            moveToLe()
            holdLe()
            notePlaces(this, scope, connection, media.places)
            importOnItsOwn(this, scope, connection, media, importChoice)
            keepAssistantConfig(scope, connection, glassesConfig, glassesSettings, assistantConfig, log)
            developer.keep(scope)
            keepCameraInLine(scope, glassesSettings, assistantConfig, log)
            keepMuseWithWakeWord(scope, glassesSettings, log)
            keepCustomWakePhrase(scope, wakePhrases, connection, assistant)
            keepFocusOnWear(scope, connection, features, hearing, log)
            keepLandscape(scope, connection, glassesSettings, glassesConfig, log)
            notifications = scope.launch {
                var shown: SessionNotification.Shown? = null
                combine(connection.state, shade.liveNow(live), outside.glimpse, ::Triple).collect { (state, now, glimpse) ->
                    // The state changes every few seconds; the notification only when what it says does.
                    val shows: SessionNotification.Shown = now ?: shade.status(state, glimpse)
                    if (shows != shown) {
                        shown = shows
                        val n = shade.of(shows)
                        posted = n
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
                    }
                    if (state.noGlasses) stopSelf()
                }
            }
        } else if (intent?.action == ACTION_RECONNECT) {
            retry()
        } else if (intent?.action == ACTION_RELOAD) {
            reload(targetFrom(intent))
        } else {
            targetFrom(intent)?.let(::switchTo)
        }
        return START_STICKY
    }

    /** Another pair asked for: the session with this one ends first, as the glasses hold one each. */
    private fun switchTo(target: GlassesTarget) {
        if (target.serial == connection.state.value.target?.serial) return
        if (live.usingWifi || media.importing.value) return
        // Asked twice in a row, the second finds this pair already chosen.
        scope.launch { connection.restart(scope, target) { it.target?.serial == target.serial } }
    }

    /** Restarts the session from the store after a backup restores or replaces keys. */
    private fun reload(target: GlassesTarget?) {
        if (live.usingWifi || media.importing.value) return
        scope.launch { connection.restart(scope, target) }
    }

    /** [reconnect]: a waiting pair is tried now, unless a new session would end the Live's or an import's on Wi-Fi. */
    private fun retry() {
        val state = connection.state.value
        if (state.link != LinkState.DISCONNECTED && state.link != LinkState.LOST) return
        if (live.usingWifi || media.importing.value) return
        scope.launch {
            // Tried again on Bluetooth: a Wi-Fi link that dropped is not one to wait for.
            connection.restart(scope, state.target?.takeIf { it.link is GlassesLink.Bluetooth }) {
                it.link != LinkState.DISCONNECTED && it.link != LinkState.LOST
            }
        }
    }

    override fun onDestroy() {
        running = false
        closing.value = true
        if (watchingBluetooth) runCatching { unregisterReceiver(bluetoothBack) }
        // Off the main thread, as an open in progress can take seconds to give up. A new session waits on
        // awaitClosed() instead, so it does not open while the glasses still hold this one.
        lasting.launch {
            try {
                // The collector stops first, so nothing is posted once the connection ends.
                notifications?.cancelAndJoin()
                connection.stop()
            } finally {
                keeper.release()
                scope.cancel()
                closing.value = false
            }
        }
        super.onDestroy()
    }

    /** Moves an RFCOMM session onto LE once LE is up, as their sleep cuts RFCOMM; never mid-stream, at most once a minute. */
    private fun moveToLe() {
        scope.launch {
            var last = 0L
            combine(connection.state, kind.overLe, keeper.connected) { state, le, held ->
                // A session moved to Wi-Fi for a lease is not on LE either, and stays where it is.
                held && !le && state.link == LinkState.READY && state.device?.streamingActive != true && state.target?.link !is GlassesLink.Wifi
            }
                .distinctUntilChanged()
                .collect { move ->
                    val now = System.currentTimeMillis()
                    if (!move || now - last < MOVE_EVERY_MS) return@collect
                    last = now
                    connection.restart(scope, connection.state.value.target)
                }
        }
    }

    // Bluetooth turned off and on kills the GATT client the keeper holds, and hold() keeps a dead one (#114).
    private val bluetoothBack = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) != BluetoothAdapter.STATE_ON) return
            val address = (connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address ?: return
            keeper.note("Bluetooth is back on, holding the glasses again")
            keeper.release()
            keeper.hold(address)
        }
    }
    private var watchingBluetooth = false

    /** Hold an LE link to the paired glasses for as long as the service runs, as the Meta app does. */
    private fun holdLe() {
        ContextCompat.registerReceiver(this, bluetoothBack, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        watchingBluetooth = true
        scope.launch {
            connection.state.map { (it.target?.link as? GlassesLink.Bluetooth)?.address }.distinctUntilChanged().collect { address ->
                if (address != null) keeper.hold(address)
            }
        }
        // Fast while they are open and talking, relaxed while folded.
        scope.launch {
            connection.state.map { it.link == LinkState.READY && it.device?.hinge == "OPEN" }.distinctUntilChanged().collect(keeper::fast)
        }
    }

    /** The target from the intent, or null to let the store decide. */
    private fun targetFrom(intent: Intent?): GlassesTarget? {
        if (intent == null) return null
        val serial = intent.getStringExtra(EXTRA_SERIAL) ?: return null
        val address = intent.getStringExtra(EXTRA_ADDRESS) ?: return null
        return GlassesTarget(GlassesLink.Bluetooth(address), serial)
    }

    companion object {
        private const val MOVE_EVERY_MS = 60_000L
        const val NOTIFICATION_ID = 1
        const val ACTION_STOP_LIVE = "com.macedonga.visor.action.STOP_LIVE"
        const val ACTION_RECONNECT = "com.macedonga.visor.action.RECONNECT"
        const val ACTION_RELOAD = "com.macedonga.visor.action.RELOAD"
        /** Only takes the foreground service's microphone type, now that Visor is in front. */
        const val ACTION_HEAR = "com.macedonga.visor.action.HEAR"

        @Volatile
        private var running = false

        private val closing = MutableStateFlow(false)

        /** Waits for a service that is ending to let go of the glasses, their LE link last. */
        suspend fun awaitClosed() {
            closing.first { !it }
        }

        /** With Visor in front: let the running service hear in the background too. */
        fun hearInBackground(context: Context) {
            if (!running || stoppedByUser.value || !bluetoothAllowed(context) || !context.allows(Manifest.permission.RECORD_AUDIO)) return
            runCatching { context.startForegroundService(Intent(context, GlassesService::class.java).setAction(ACTION_HEAR)) }
        }

        const val EXTRA_ADDRESS = "com.macedonga.visor.extra.ADDRESS"
        const val EXTRA_SERIAL = "com.macedonga.visor.extra.SERIAL"

        /** The person disconnected: Home does not start the service again until a start or reconnect. */
        private val _stoppedByUser = MutableStateFlow(false)
        val stoppedByUser: StateFlow<Boolean> = _stoppedByUser.asStateFlow()

        fun start(context: Context, target: GlassesTarget? = null) {
            _stoppedByUser.value = false
            if (!bluetoothAllowed(context)) return
            val intent = Intent(context, GlassesService::class.java)
            if (target != null) (target.link as? GlassesLink.Bluetooth)?.let { intent.putExtra(EXTRA_SERIAL, target.serial).putExtra(EXTRA_ADDRESS, it.address) }
            startInFront(context, intent)
        }

        /** Start the service, or have the running one try the glasses again now. */
        fun reconnect(context: Context) {
            _stoppedByUser.value = false
            if (!bluetoothAllowed(context)) return
            startInFront(context, Intent(context, GlassesService::class.java).setAction(ACTION_RECONNECT))
        }

        /** Start the service, or restart its session so newly restored keys take effect. */
        fun reload(context: Context, target: GlassesTarget? = null) {
            _stoppedByUser.value = false
            if (!bluetoothAllowed(context)) return
            val intent = Intent(context, GlassesService::class.java).setAction(ACTION_RELOAD)
            if (target != null) (target.link as? GlassesLink.Bluetooth)?.let { intent.putExtra(EXTRA_SERIAL, target.serial).putExtra(EXTRA_ADDRESS, it.address) }
            startInFront(context, intent)
        }

        /** From the background, Android may refuse a foreground start: the next start from the app tries again. */
        private fun startInFront(context: Context, intent: Intent) {
            try {
                context.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                Log.w("GlassesService", "Not started: ${e.message}")
            }
        }

        // Checked before a foreground start: a service that stops before startForeground crashes the app.
        private fun bluetoothAllowed(context: Context) = context.allows(Manifest.permission.BLUETOOTH_CONNECT)

        fun stop(context: Context) {
            context.stopService(Intent(context, GlassesService::class.java))
        }

        fun disconnect(context: Context) {
            _stoppedByUser.value = true
            stop(context)
        }
    }
}
