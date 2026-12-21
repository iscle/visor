package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.GlassesMicRecognizer
import com.macedonga.visor.data.assistant.ToolDescription
import com.macedonga.visor.data.glasses.session.DataXConnection
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred

/** A link's channel, stream and session state: read by anyone, changed only by [Svc15Session]. */
internal interface Svc15Channels {
    // Whether the current turn is a session (SCI) one, which only plays streamed answers.
    val sessionTurn: Boolean

    // The interaction the microphone is open for.
    val listening: String?
    val m0: Int?
    val s0: Int?

    // The assistant protocol version from their init answer; 0 takes no segmented messages.
    val protocol: Int

    // The stream id the glasses allocate per interaction, from their own 5002.
    val streamIds: Map<String, String>
    val latestStream: String
    val currentPartner: PartnerSession?

    // The glasses' assistant language, from their 1026. US until it comes: it also decides if their own voice speaks.
    val glassesLocale: Locale

    // The end of the microphone's current stream as the phone hears it.
    val recognitionDone: CompletableDeferred<Unit>

    // ev57's field 30, MobileConfig assistant_on_sn.simplify_mwa_message_forwarding. Off (the factory value),
    // the glasses act on a VARM the moment it lands and end the turn there.
    val simplified: Boolean
}

/** svc15 state for one Bluetooth session. */
internal class Svc15Link(
    val mux: DataXConnection,
    private val glassesVoice: () -> String?,
    private val chosenLocale: () -> Locale?,
    internal val channels: Svc15Channels,
) : Svc15Channels by channels {
    // Each request's session when it and the microphone's interaction differ.
    val sessionOf = ConcurrentHashMap<String, String>()
    val earsOf = ConcurrentHashMap<String, GlassesMicRecognizer>()
    val m0Answered = CompletableDeferred<Unit>()
    val s0Answered = CompletableDeferred<Unit>()

    // Interactions whose ev71 has gone out.
    val speechStarted: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    val partnerTurns: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    val partnerSessions = ConcurrentHashMap<String, PartnerSession>()
    fun partnerInteraction(id: String): String = partnerSessions[id]?.initialInteraction ?: id
    fun partnerSession(id: String): PartnerSession? = partnerSessions[sessionOf[id] ?: id]
    fun partnerCanAnswer(id: String): Boolean = partnerSession(id)?.let {
        verified(it) && it.interaction == id && id !in closed
    } ?: (id !in partnerTurns)

    fun ended(s: PartnerSession) = s.id in closed
    fun verified(s: PartnerSession) = s.wake.isCompleted && !ended(s)
    fun end(s: PartnerSession) {
        closed.add(s.id)
        s.microphoneEnded = true
        s.wake.complete(false)
    }

    // A start that cannot be served: closed and marked claimed, so no path answers it.
    fun drop(id: String) {
        closed += id
        claimed += id
        speechStarted += id
    }

    /** The turn for an utterance ending at [endMs]: the first, then one more once the last is answered and closed. */
    fun claim(s: PartnerSession, endMs: Long): String? = synchronized(s) {
        val first = s.initialInteraction !in claimed
        val busy =
            !first && (s.interaction !in answered || s.interaction !in closed || s.microphoneEnded)
        if (ended(s) || busy || endMs <= s.lastSpeechEnd) return null
        s.interaction = if (first) s.initialInteraction else UUID.randomUUID().toString()
        s.lastSpeechEnd = endMs
        claimed.add(s.interaction)
        s.interaction
    }

    // Interactions whose answer has been spoken: what is said after is a follow-up.
    val answered: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    // Interactions the glasses have closed: an answer that comes later would talk over the next one.
    val closed: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    // Interactions an answer path has claimed: no other path answers them.
    val claimed: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    // Questions asked with the wake word rather than as a follow-up: they continue a conversation only right after it.
    val fresh: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    // Questions the wearer's own wake phrase started, by the phrase: they go to its server (#100).
    val byPhrase = ConcurrentHashMap<String, String>()

    // What the phone heard on each microphone stream, for a speech language the glasses do not have.
    val heard = ConcurrentHashMap<String, CompletableDeferred<String>>()
    val words = ConcurrentHashMap<String, MutableList<String>>()

    val locale: Locale get() = chosenLocale() ?: glassesLocale

    // A partner (3p_) voice: the phone hears and speaks for the glasses.
    val foreign: Boolean get() = glassesVoice()?.startsWith("3p_") == true

    // Segmented messages being put back together.
    val segments = Segments()

    // The microphone's last header named audio the decoder cannot take: its stream is not listened to.
    @Volatile
    var micRefused = false

    // The text the glasses read in each question's photo, from their ev65; and the questions whose ev74 said it comes.
    private val ocr = ConcurrentHashMap<String, CompletableDeferred<String>>()
    val ocrComing: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    fun ocrOf(interaction: String): CompletableDeferred<String> =
        ocr.getOrPut(interaction) { CompletableDeferred() }

    // The glasses' tool calls waiting for their ev312, by JSON-RPC id; and device intents waiting for their ev381.
    val calls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    val handovers = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String>>>()
    val callIds = AtomicInteger(1)

    // The glasses' tool descriptions from tools/list, by name, and when to ask again after no answer.
    val described = ConcurrentHashMap<String, ToolDescription>()
    @Volatile
    var describeAgainAt = 0L

    // The Display's interactions for questions typed in the app, to the app's turn for each.
    val typedOf = ConcurrentHashMap<String, String>()

    // The model can ask for more than one photo in a turn, so keep the flag across retries.
    val onFrameKillswitch = ConcurrentHashMap<String, Boolean>()
    fun rememberKillswitch(id: String, value: Boolean?) {
        // A repeated start without the flag must not leave the earlier value behind.
        if (value == null) {
            onFrameKillswitch.remove(id)
            return
        }
        if (onFrameKillswitch.size >= 8) onFrameKillswitch.keys.firstOrNull { it != id }
            ?.let(onFrameKillswitch::remove)
        onFrameKillswitch[id] = value
    }

    // Questions typed or handwritten on the Display (ev341): no microphone, so no stream id for the phone's voice.
    val written: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
}

/** A 3p session: its wake check and its turn now; answered and closed are the link's sets. */
internal class PartnerSession(val id: String, val initialInteraction: String) {
    val wake = CompletableDeferred<Boolean>()
    @Volatile
    var microphoneEnded = false
    @Volatile
    var interaction = initialInteraction
    var lastSpeechEnd = -1L

    // The segments of a turn that is waiting for its last ones before it is answered.
    var joining: MutableList<String>? = null
}
