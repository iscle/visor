package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.domain.model.settings.CWW_KEY
import com.macedonga.visor.domain.model.settings.asBool
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tells the assistant the phrase enrolled on the connected pair, so the phone hears it as a wake word too. */
class CustomWakePhraseKeeper @Inject constructor(
    private val phrases: DefaultWakePhraseRepository,
    private val connection: DefaultGlassesRepository,
    private val assistant: DefaultAssistantRepository,
) : SessionWatcher {
    override fun start(scope: CoroutineScope) {
        scope.launch {
            connection.pairSerial.collect { serial ->
                assistant.customWakePhrase = phrases.enrolled(serial)
            }
        }
    }
}

/** With a custom phrase on the glasses, turns hatch_enabled on after each read: newer firmware wakes on the phrase only with it. */
class MuseWakeWordKeeper @Inject constructor(private val settings: DefaultGlassesSettingsRepository, private val log: DefaultEventLogRepository) : SessionWatcher {
    override fun start(scope: CoroutineScope) {
    scope.launch {
        settings.state.map { it.readAt }.distinctUntilChanged().collect { readAt ->
            if (readAt == null || settings.value(CWW_KEY)
                    ?.let { it.asBool() } != true
            ) return@collect
            val state = settings.state.value
            if (MUSE_KEY in state.pending || MUSE_KEY in state.kept || settings.value(MUSE_KEY)
                    ?.let { it.asBool() } == true
            ) return@collect
            if (settings.writeQuietly(
                    MUSE_KEY,
                    "true"
                )
            ) log.add("Custom wake word: turning on the glasses' Muse switch, which newer firmware wants for it. With it on, notifications are read out late")
        }
    }
    }
}

private const val MUSE_KEY = "hatch_enabled"
