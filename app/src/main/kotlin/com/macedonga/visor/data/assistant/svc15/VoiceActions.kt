package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.AppClaim
import com.macedonga.visor.data.assistant.AppVoices
import com.macedonga.visor.data.assistant.Conversation
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.GlassesToolbox
import com.macedonga.visor.data.assistant.Messaging
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.Phone
import com.macedonga.visor.data.assistant.PhoneDone
import com.macedonga.visor.data.assistant.Visual
import com.macedonga.visor.data.assistant.slot
import com.macedonga.visor.data.assistant.why
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.MediaControl
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What a question asks the phone to do rather than the model: a reply, the player, an app, the glasses' own intents. */
internal class VoiceActions(
    private val connection: DefaultGlassesRepository,
    private val brain: ModelConversation,
    private val diary: DefaultDiaryRepository,
    private val session: Svc15Session,
    private val wire: Svc15Wire,
    private val answering: Answering,
    private val turns: TurnBook,
    private val tools: GlassesToolCalls,
    /** Conversation focus, which the phone starts when the wearer asks for it by voice. */
    private val hearing: DefaultHearingRepository,
    /** The phone's player, for pausing, resuming and skipping by voice. */
    private val phone: Phone,
    /** Apps that answer the questions naming them, through the VDK. */
    private val apps: AppVoices,
    /** The connected glasses have a display. */
    private val display: () -> Boolean,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    private val snApp = SnApp()

    /** The phone's messaging, for replies by voice and the model's message tools; set by the notification listener. */
    @Volatile
    var messaging: Messaging? = null
        set(value) {
            field = value
            brain.messaging = value
        }

    // A reply asked for and not yet dictated: the next request's words are its text.
    private class AwaitingReply(val conversation: Conversation, val until: Long)

    @Volatile
    private var awaitingReply: AwaitingReply? = null

    /** A reply was asked for and its words have not come yet. */
    fun replyAwaited(): Boolean = awaitingReply?.takeIf { System.currentTimeMillis() < it.until } != null

    /** An intent the glasses or the phone carry out themselves, with nothing for the model to answer: true when [intent] is one. */
    fun doneWithoutModel(intent: String): Boolean {
        when (intent) {
            // The glasses fulfil this one themselves, by switching the session to Live AI; an answer would talk over it.
            "IN:START_LIVE_AI" -> say("Live AI asked for; the glasses start it themselves")
            // "Hey Meta" and nothing after it: the glasses close the turn at once.
            "IN:WAKE_WORD" -> Unit
            // Meta's server answers these with an action Visor cannot write; the phone starts and stops it itself.
            "IN:START_CONVERSATION_FOCUS", "IN:STOP_CONVERSATION_FOCUS", "IN:PAUSE_CONVERSATION_FOCUS", "IN:RESUME_CONVERSATION_FOCUS" -> {
                say("Conversation focus: $intent")
                when (intent) {
                    "IN:START_CONVERSATION_FOCUS" -> hearing.start(null)
                    "IN:RESUME_CONVERSATION_FOCUS" -> hearing.resume()
                    else -> hearing.stop()
                }
            }
            // The same for a group conversation: the glasses' group app (svc28 app 47) finds or opens the group itself.
            "IN:START_GROUP_CONVERSATION", "IN:JOIN_GROUP_CONVERSATION", "IN:LEAVE_GROUP_CONVERSATION" -> {
                if (intent == "IN:LEAVE_GROUP_CONVERSATION") connection.submit {
                    it.sendOnService(
                        SVC_STATUS,
                        SnApp.MT_STOP_APP,
                        snApp.stop(APP_GROUP_CONVERSATIONS)
                    )
                }
                else connection.submit {
                    it.sendOnService(
                        SVC_STATUS,
                        SnApp.MT_START_APP,
                        snApp.app(APP_GROUP_CONVERSATIONS)
                    )
                }
                say("Group conversation: $intent")
            }

            else -> return false
        }
        return true
    }

    /** A question in words: a dictated reply, a reply asked for, a media control done on the phone, or an answer. */
    fun dispatch(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        intent: String,
        slots: Any?,
        visual: Visual,
        body: ByteArray,
        glasses: GlassesToolbox?,
    ) {
        val waiting = awaitingReply?.takeIf { System.currentTimeMillis() < it.until }
        when {
            // The glasses' own words for giving up.
            waiting != null && intent in CANCEL_INTENTS -> {
                awaitingReply = null
                say("Reply to ${waiting.conversation.sender} cancelled ($intent)")
            }
            // The message itself, as the glasses heard it: their content slot, else the whole utterance.
            waiting != null -> scope.launch {
                sendReply(
                    l,
                    interaction,
                    transcript,
                    waiting.conversation,
                    slots.slot("SL:CONTENT_EXACT").ifEmpty { transcript })
            }

            intent == "IN:REPLY_MESSAGE" -> scope.launch {
                replyRequested(
                    l,
                    interaction,
                    transcript,
                    slots.slot("SL:CONTENT_EXACT")
                )
            }
            // A device action the glasses understood: they run it, and the model answers only if they do not.
            display() && intent in DEVICE_INTENTS -> scope.launch {
                if (!handOver(l, interaction, transcript, body, intent)) answering.answer(
                    l,
                    interaction,
                    transcript,
                    visual,
                    glasses
                )
            }
            // Left to the server by the glasses: the phone's player does them at once.
            intent in MEDIA_CONTROLS -> scope.launch {
                mediaControl(
                    l,
                    interaction,
                    transcript,
                    MEDIA_CONTROLS.getValue(intent)
                )
            }

            else -> {
                // A question that names an app goes to the app, not the model. A partner turn keeps Meta's own flow.
                val claim = if (interaction in l.partnerTurns) null else apps.claim(transcript)
                if (claim != null) scope.launch {
                    appAnswer(
                        l,
                        interaction,
                        transcript,
                        intent,
                        claim
                    )
                }
                else scope.launch { answering.answer(l, interaction, transcript, visual, glasses) }
            }
        }
    }

    /** [claim]'s app answers the question, in the glasses' voice; when it does not in time, the wearer hears so. */
    private suspend fun appAnswer(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        intent: String,
        claim: AppClaim
    ) {
        if (!answering.awaitPartnerWake(l, interaction)) return
        val started = System.currentTimeMillis()
        turns.record(TurnRecord(interaction, started, transcript))
        say("${claim.app} answers $interaction")
        session.show(l, AssistantPhase.THINKING)
        val waiting = scope.launch { wire.holdOn(l, interaction) }
        val budget = turns.budgetMs()
        val reply = try {
            apps.answer(claim, interaction, transcript, intent, budget)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("${claim.app} failed to answer: ${e.message}")
            null
        }
        if (reply == null) {
            waiting.cancel()
            turns.update(interaction) { it.copy(problem = TurnProblem.Failed("${claim.app} did not answer")) }
            return answering.speakTurn(
                l,
                interaction,
                transcript,
                "Tell the wearer that the app ${claim.app} did not answer."
            )
        }
        val answered = listOf(ToolAction(claim.app, "answered", true))
        turns.update(interaction) {
            it.copy(
                answer = reply.text,
                modelMs = System.currentTimeMillis() - started,
                actions = answered
            )
        }
        try {
            // With simplified forwarding the VARM goes with the first audio: the keep-alive runs until then.
            val sentMs = answering.deliver(
                l, interaction, transcript, reply.text, listen = reply.listen,
                speaking = { if (l.simplified) waiting.cancel() },
            )
            l.answered.add(interaction)
            turns.update(interaction) { it.copy(sentMs = sentMs) }
        } catch (error: Exception) {
            say("${claim.app}'s answer did not reach the glasses: ${error.message}")
            turns.update(interaction) { it.copy(problem = TurnProblem.Failed(error.why())) }
        } finally {
            waiting.cancel()
            session.show(l, AssistantPhase.LISTENING)
        }
    }

    // --- replying ------------------------------------------------------------

    private suspend fun replyRequested(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        content: String
    ) {
        val conversation = messaging?.lastAnnounced()
        if (conversation != null && content.isNotEmpty()) return sendReply(
            l,
            interaction,
            transcript,
            conversation,
            content
        )
        turns.record(TurnRecord(interaction, System.currentTimeMillis(), transcript))
        if (conversation == null) return answering.speakTurn(
            l,
            interaction,
            transcript,
            "Tell the wearer there is no message to reply to."
        )
        awaitingReply = AwaitingReply(conversation, System.currentTimeMillis() + REPLY_WAIT_MS)
        say("Asking what to reply to ${conversation.sender} on ${conversation.app}")
        answering.speakTurn(
            l,
            interaction,
            transcript,
            "Ask the wearer what they want to reply to ${conversation.sender}."
        )
    }

    private suspend fun sendReply(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        conversation: Conversation,
        text: String
    ) {
        awaitingReply = null
        turns.record(TurnRecord(interaction, System.currentTimeMillis(), transcript))
        val messenger = messaging
        val why =
            if (messenger == null) "the notification listener is not running" else messenger.reply(
                conversation,
                text
            )
        say(if (why == null) "Replied to ${conversation.sender} on ${conversation.app}: \"$text\"" else "Could not reply to ${conversation.sender}: $why")
        answering.speakTurn(
            l, interaction, transcript,
            if (why == null) "Tell the wearer the reply to ${conversation.sender} was sent." else "Tell the wearer the reply to ${conversation.sender} could not be sent.",
        )
    }

    private suspend fun mediaControl(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        control: MediaControl
    ) {
        val done = phone.control(control)
        turns.record(
            TurnRecord(
                interaction,
                System.currentTimeMillis(),
                transcript,
                actions = listOf(done.action(control))
            )
        )
        val failure = when (done) {
            is PhoneDone.Failed -> done.why
            is PhoneDone.Played, is PhoneDone.Opened, is PhoneDone.TapToOpen -> null
        }
        say(if (failure == null) "${control.what}: done in ${done.app.ifEmpty { "the phone's player" }}" else "${control.what} did not work: $failure")
        answering.speakTurn(
            l, interaction, transcript,
            if (failure == null) "Tell the wearer in two or three words that ${control.done}."
            else "Tell the wearer briefly that it did not work: $failure.",
        )
    }

    /**
     * A device intent the glasses understood, handed back to them. True when they ran it and the wearer hears it done;
     * false leaves the turn to the model.
     */
    private suspend fun handOver(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        body: ByteArray,
        intent: String
    ): Boolean {
        val (done, message) = tools.handOver(l, interaction, body) ?: return false
        say("Glasses intent $intent handed back: ${if (done) "done" else "not done"} ($message)")
        if (!done) return false
        if (diary.turn(interaction) == null) turns.record(
            TurnRecord(
                interaction,
                System.currentTimeMillis(),
                transcript
            )
        )
        answering.speakTurn(
            l,
            interaction,
            transcript,
            "Tell the wearer in two or three words that it is done."
        )
        return true
    }

    companion object {
        // How long a reply asked for waits for its words.
        private const val REPLY_WAIT_MS = 30_000L

        private const val APP_GROUP_CONVERSATIONS = CompanionDeviceAppID.GROUP_CONVERSATIONS_VALUE

        /** What the glasses understand as giving up a reply. */
        private val CANCEL_INTENTS =
            setOf("IN:CANCEL", "IN:NEVER_MIND", "IN:STOP", "IN:NEGATE_INTENT", "IN:CANCEL_MESSAGE")

        /** The glasses' own device intents Visor hands back to them (ev380) on a Display: volume and brightness only. */
        private val DEVICE_INTENTS = setOf(
            "IN:SET_VOLUME",
            "IN:INCREASE_VOLUME",
            "IN:DECREASE_VOLUME",
            "IN:MUTE_VOLUME",
            "IN:UNMUTE_VOLUME",
            "IN:SET_BRIGHTNESS",
            "IN:INCREASE_BRIGHTNESS",
            "IN:DECREASE_BRIGHTNESS",
            "IN:MAXIMIZE_BRIGHTNESS",
        )

        /** What the glasses understand as pausing, resuming or skipping what plays. */
        private val MEDIA_CONTROLS = mapOf(
            "IN:PAUSE_MUSIC" to MediaControl.PAUSE,
            "IN:PAUSE_MEDIA" to MediaControl.PAUSE,
            "IN:PAUSE_PODCAST" to MediaControl.PAUSE,
            "IN:PAUSE_AUDIOBOOK" to MediaControl.PAUSE,
            "IN:RESUME_MUSIC" to MediaControl.RESUME,
            "IN:RESUME_MEDIA" to MediaControl.RESUME,
            "IN:RESUME_PODCAST" to MediaControl.RESUME,
            "IN:STOP_MUSIC" to MediaControl.STOP,
            "IN:STOP_MEDIA" to MediaControl.STOP,
            "IN:STOP_PODCAST" to MediaControl.STOP,
            "IN:STOP_AUDIOBOOK" to MediaControl.STOP,
            "IN:SKIP_TRACK_MUSIC" to MediaControl.NEXT,
            "IN:PLAY_NEXT_SONG" to MediaControl.NEXT,
            "IN:PREVIOUS_TRACK_MUSIC" to MediaControl.PREVIOUS,
            "IN:PLAY_PREVIOUS_SONG" to MediaControl.PREVIOUS,
            "IN:REPLAY_MUSIC" to MediaControl.RESTART,
            "IN:START_OVER_MEDIA" to MediaControl.RESTART,
        )
    }
}
