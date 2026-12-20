package com.macedonga.visor.data.diagnostics

import android.util.Log
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.ChatGptPlan
import com.macedonga.visor.data.assistant.Hearing
import com.macedonga.visor.data.assistant.SVC_ASSISTANT
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.assistant.VoiceNotes
import com.macedonga.visor.data.media.AutoCapture
import com.macedonga.visor.data.assistant.mcp.McpHub
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.GlassesWifi
import com.macedonga.visor.data.glasses.connection.Shutter
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.glasses.transport.LeKeeper
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.internet.PhoneInternet
import com.macedonga.visor.data.live.LiveStream
import com.macedonga.visor.data.live.SVC_HN_SCREENCAST
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.media.Albums
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.data.phone.PhoneActions
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.LinkState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Puts the notes of the connection, media, settings, assistant and phone parts in the event log. */
@Singleton
class LogFeed @Inject constructor(
    private val log: EventLog,
    private val connection: GlassesConnection,
    keeper: LeKeeper,
    media: MediaImport,
    albums: Albums,
    settings: GlassesSettings,
    wifi: GlassesWifi,
    live: LiveStream,
    assistant: Assistant,
    tools: McpHub,
    timers: Timers,
    voiceNotes: VoiceNotes,
    autoCapture: AutoCapture,
    hearing: Hearing,
    shutter: Shutter,
    phone: PhoneActions,
    chatGpt: ChatGptPlan,
    stores: Stores,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch {
            var last = GlassesState()
            connection.state.collect { state ->
                describeChange(last, state)
                last = state
            }
        }
        scope.launch {
            connection.serviceData.collect { data ->
                // svc15 logs itself; the tunnel, the fetcher and screencast chunks are too many to list.
                if (data.serviceId in QUIET) return@collect
                add("Message from service ${data.serviceId}, type ${data.messageType}, ${data.payload.size} bytes")
                // Debug builds also print the bytes, so a service Visor does not answer can be read over adb.
                if (BuildConfig.DEBUG) {
                    Log.i("VisorSvc", "svc ${data.serviceId} type ${data.messageType} " + data.payload.toHexString(0, minOf(400, data.payload.size)))
                }
            }
        }
        listOf(
            "Warning: " to connection.warnings,
            "Media: " to media.notes,
            "Albums: " to albums.notes,
            "Settings: " to settings.notes,
            "Wi-Fi networks: " to wifi.notes,
            "Live: " to live.notes,
            "Assistant: " to assistant.notes,
            "Tools: " to tools.notes,
            "" to keeper.notes,
            "Timers: " to timers.notes,
            "Voice notes: " to voiceNotes.events,
            "Autocapture: " to autoCapture.notes,
            "Hearing: " to hearing.notes,
            "Capture: " to shutter.notes,
            "Phone: " to phone.notes,
            "Custom wake word: " to assistant.wakeWord.notes,
            "ChatGPT: " to chatGpt.notes,
            "Saved settings: " to stores.notes,
        ).forEach { (tag, notes) -> scope.launch { notes.collect { add(tag + it) } } }
    }

    private fun add(text: String) = log.add(text)

    private fun describeChange(before: GlassesState, now: GlassesState) {
        val t = now.target
        if (t != null && t != before.target) add("Glasses: ${t.serial} at ${t.link}")
        if (now.noGlasses && !before.noGlasses) add("No glasses set up")
        if (now.link != before.link) add("Link: ${now.link.words()} [${now.link}]")
        if (now.link == LinkState.READY && before.link != LinkState.READY) connection.handshake?.let { add("Link handshake: $it") }
        if (now.reason != before.reason && now.reason.isNotBlank()) add("Reason: ${now.reason}")
        if (now.failure != before.failure) now.failure?.let { add("Connect failed: ${it.words()} [$it]") }
        if (now.diagnosis != before.diagnosis) now.diagnosis?.let { add("Verdict: ${it.words()} [$it]") }
        if (now.info != before.info) now.info?.let { add("Glasses build: ${it.build}, model ${it.model}") }
        if (before.device == null && now.device != null) add("Device status arrived")
        val old = before.device
        val d = now.device
        if (d != null) {
            if (d.hinge != old?.hinge) add("Hinge: ${d.hinge}")
            d.battery?.let { b -> if (b.charging != old?.battery?.charging) add("Charging: ${b.charging} (${b.percent}%)") }
            if (d.deepSleepPending != old?.deepSleepPending || d.inDeepSleep != old?.inDeepSleep) {
                add("Power: deep sleep pending ${d.deepSleepPending}, in deep sleep ${d.inDeepSleep}")
            }
        }
    }

    private companion object {
        val QUIET = setOf(SVC_ASSISTANT, DataFetcher.SVC, PhoneInternet.SVC, SVC_HN_SCREENCAST)
    }
}
