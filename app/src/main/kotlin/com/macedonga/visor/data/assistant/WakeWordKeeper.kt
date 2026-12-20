package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.domain.model.settings.CWW_KEY
import com.macedonga.visor.domain.model.settings.asBool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tells the assistant the phrase enrolled on the connected pair, so the phone hears it as a wake word too. */
fun keepCustomWakePhrase(
    scope: CoroutineScope,
    phrases: WakePhrases,
    connection: GlassesConnection,
    assistant: Assistant
) {
    scope.launch {
        connection.pair.collect { serial ->
            assistant.customWakePhrase = phrases.enrolled(serial)
        }
    }
}

/** With a custom phrase on the glasses, turns hatch_enabled on after each read: newer firmware wakes on the phrase only with it. */
fun keepMuseWithWakeWord(scope: CoroutineScope, settings: GlassesSettings, log: EventLog) {
    scope.launch {
        settings.state.map { it.readAt }.distinctUntilChanged().collect { readAt ->
            if (readAt == null || settings.value(CWW_KEY)
                    ?.let { asBool(it) } != true
            ) return@collect
            val state = settings.state.value
            if (MUSE_KEY in state.pending || MUSE_KEY in state.kept || settings.value(MUSE_KEY)
                    ?.let { asBool(it) } == true
            ) return@collect
            if (settings.writeQuietly(
                    MUSE_KEY,
                    "true"
                )
            ) log.add("Custom wake word: turning on the glasses' Muse switch, which newer firmware wants for it. With it on, notifications are read out late")
        }
    }
}

private const val MUSE_KEY = "hatch_enabled"
