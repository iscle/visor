package com.macedonga.visor.data.gallery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Size
import com.macedonga.visor.R
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.domain.repository.media.ImportChoiceRepository
import com.macedonga.visor.util.wifiDirectAllowed
import com.macedonga.visor.util.wifiIsOn
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The person's choice, kept on the phone. Charging is the default: the glasses are idle and on power then. */
@Singleton
class DefaultImportChoiceRepository @Inject constructor(stores: Stores) : ImportChoiceRepository {
    private val saved = stores.part(Shelf.SETTINGS, "import", AutoImport.CHARGING)
    override val mode: StateFlow<AutoImport> get() = saved.state

    override fun set(mode: AutoImport) = saved.update { mode }
}

/** Imports what is new on the glasses as [DefaultImportChoiceRepository] says, then posts how many came. */
class AutoImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val components: AppComponents,
    private val connection: DefaultGlassesRepository,
    private val media: DefaultMediaImportRepository,
    private val choice: DefaultImportChoiceRepository,
) : SessionWatcher {
    override fun start(scope: CoroutineScope) {
    scope.launch {
        var lastTry = 0L
        var failed = false
        while (true) {
            delay(CHECK_MS)
            val mode = choice.mode.value
            val state = connection.state.value
            val device = state.deviceState
            val fresh = media.fresh.value
            val wanted = mode != AutoImport.OFF &&
                    state.link == LinkState.READY &&
                    (mode == AutoImport.ALWAYS || device?.battery?.charging == true) &&
                    device?.streamingActive != true &&
                    !media.importing.value && media.inFlight.value.isEmpty() &&
                    fresh.isNotEmpty() &&
                    context.wifiIsOn() && context.wifiDirectAllowed()
            val now = System.currentTimeMillis()
            if (!wanted || now - lastTry < if (failed) RETRY_MS else SPACING_MS) continue
            lastTry = now
            val before = media.saved.value
            val last = MutableStateFlow<String?>(null)
            val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                media.imported.collect {
                    last.value = it
                }
            }
            media.importAllNew()
            // Done once nothing is moving or waiting to be put together, or after a generous while.
            if (withTimeoutOrNull(START_TIMEOUT_MS) { media.importing.first { it } } != null) {
                withTimeoutOrNull(DONE_TIMEOUT_MS) {
                    media.importing.first { !it }
                    media.inFlight.first { it.isEmpty() }
                }
            }
            watch.cancel()
            val came = media.saved.value - before
            failed = came <= 0
            if (came > 0) notifyImported(came, last.value?.let { media.index.entries.value[it]?.uri })
        }
    }
    }

private fun notifyImported(count: Int, uri: String?) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(
            CHANNEL,
            context.getString(R.string.import_channel),
            NotificationManager.IMPORTANCE_LOW
        ),
    )
    val open = PendingIntent.getActivity(
        context, 1,
        components.screen(Destination.GALLERY).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val notification = Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_visor)
        .setContentTitle(context.resources.getQuantityString(R.plurals.import_done, count, count))
        .setLargeIcon(uri?.let {
            runCatching {
                context.contentResolver.loadThumbnail(
                    Uri.parse(it),
                    Size(256, 256),
                    null
                )
            }.getOrNull()
        })
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    manager.notify(NOTIFICATION_ID, notification)
}
}

private const val CHANNEL = "imports"
private const val NOTIFICATION_ID = 7
private const val CHECK_MS = 15_000L
private const val SPACING_MS = 60_000L
private const val RETRY_MS = 10 * 60_000L
private const val START_TIMEOUT_MS = 10_000L
private const val DONE_TIMEOUT_MS = 15 * 60_000L
