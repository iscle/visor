package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.GlassesMicRecognizer
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one owner of the assistant link's state: which link is current, the microphone stream, and each link's channel
 * and stream state. Changes go through [confined]; reads are of volatile fields and take no lock.
 */
internal class Svc15Session(
    private val glassesVoice: () -> String?,
    private val chosenLocale: () -> Locale?,
) {
    // A Mutex, not an actor: the writers are already coroutines, and an uncontended lock adds no dispatch, so sends keep their timing.
    private val lock = Mutex()

    @Volatile
    var link: Svc15Link? = null
        private set

    // The ears for one turn's microphone, and when its stream ended.
    @Volatile
    var ears: GlassesMicRecognizer? = null
        private set
    @Volatile
    var micEnded: CompletableDeferred<Unit>? = null
        private set
    private var again: Job? = null

    private val _phase = MutableStateFlow(AssistantPhase.WAITING)
    val phase: StateFlow<AssistantPhase> = _phase.asStateFlow()

    /** Runs [change] alone: one at a time, in the order asked. Not suspending, it cannot hold the lock over a send. */
    internal suspend fun <T> confined(change: () -> T): T = lock.withLock { change() }

    fun newLink(mux: DataXConnection): Svc15Link = Svc15Link(mux, glassesVoice, chosenLocale, Owned())

    /** [l] becomes the link, the one before it dropped. */
    suspend fun open(l: Svc15Link) = confined {
        dropLink()
        link = l
    }

    /** The link went or is replaced: its partner sessions end and the ears for its microphone stop. */
    suspend fun drop() = confined { dropLink() }

    private fun dropLink() {
        link?.let { k -> k.partnerSessions.values.forEach(k::end) }
        ears?.stop()
        ears = null
        link = null
    }

    suspend fun messages(l: Svc15Link, channel: Int) = confined { l.owned.m0 = channel }
    suspend fun streams(l: Svc15Link, channel: Int) = confined { l.owned.s0 = channel }
    suspend fun protocol(l: Svc15Link, version: Int) = confined { l.owned.protocol = version }
    suspend fun glassesLocale(l: Svc15Link, locale: Locale) = confined { l.owned.glassesLocale = locale }
    suspend fun simplified(l: Svc15Link, on: Boolean) = confined { l.owned.simplified = on }
    suspend fun sessionTurn(l: Svc15Link, on: Boolean) = confined { l.owned.sessionTurn = on }
    suspend fun partner(l: Svc15Link, partner: PartnerSession?) = confined { l.owned.currentPartner = partner }

    /** The current partner session, if any, ends. */
    suspend fun endPartner(l: Svc15Link) = confined {
        l.currentPartner?.let(l::end)
        l.owned.currentPartner = null
    }

    /** The glasses' own stream header: its stream id for [interaction], and the latest. */
    suspend fun stream(l: Svc15Link, interaction: String, stream: String) = confined {
        l.owned.streamIds[interaction] = stream
        l.owned.latestStream = stream
    }

    /** [stream] for [interaction] unless a header gave it one. */
    suspend fun streamIfNone(l: Svc15Link, interaction: String, stream: String) = confined {
        if (!l.owned.streamIds.containsKey(interaction)) l.owned.streamIds[interaction] = stream
    }

    /**
     * The microphone opens for [interaction]: the stream before it ends, and [ears] (given its end and the
     * recogniser's) hears this one. Null when its partner session has ended or [ears] made none.
     */
    suspend fun listen(
        l: Svc15Link,
        interaction: String,
        ears: (ended: CompletableDeferred<Unit>, heard: CompletableDeferred<Unit>) -> GlassesMicRecognizer?,
    ): CompletableDeferred<Unit>? = confined {
        if (l.partnerSessions[interaction]?.let(l::ended) == true) return@confined null
        l.listening?.let { l.partnerSessions[it] }?.takeIf { it.id != interaction }?.let(l::end)
        this.ears?.stop()
        val ended = CompletableDeferred<Unit>().also { micEnded = it }
        val heard = CompletableDeferred<Unit>().also { l.owned.recognitionDone = it }
        l.owned.listening = interaction
        val made = ears(ended, heard) ?: return@confined null
        if (l.earsOf.size >= 4) l.earsOf.keys.firstOrNull { k -> k != interaction }
            ?.let(l.earsOf::remove)
        l.earsOf[interaction] = made
        this.ears = made
        made.start()
        ended
    }

    /** The microphone's stream ended. */
    suspend fun streamEnded(l: Svc15Link) = confined {
        l.listening?.let { l.partnerSessions[it] }?.microphoneEnded = true
        micEnded?.complete(Unit)
        ears?.finish()
    }

    /** A registration again, by [start], in place of one still waiting. */
    suspend fun registerAgain(start: () -> Job) = confined {
        again?.cancel()
        again = start()
    }

    // A turn on a link that has gone leaves the phase alone.
    fun show(l: Svc15Link, p: AssistantPhase) {
        if (link === l) _phase.value = p
    }

    fun show(p: AssistantPhase) {
        _phase.value = p
    }

    private val Svc15Link.owned: Owned get() = channels as Owned

    private class Owned : Svc15Channels {
        @Volatile
        override var sessionTurn = false
        @Volatile
        override var listening: String? = null
        @Volatile
        override var m0: Int? = null
        @Volatile
        override var s0: Int? = null
        @Volatile
        override var protocol = 0
        override val streamIds = ConcurrentHashMap<String, String>()
        @Volatile
        override var latestStream = ""
        @Volatile
        override var currentPartner: PartnerSession? = null
        @Volatile
        override var glassesLocale: Locale = Locale.US
        @Volatile
        override var recognitionDone = CompletableDeferred<Unit>()
        @Volatile
        override var simplified = true
    }
}
