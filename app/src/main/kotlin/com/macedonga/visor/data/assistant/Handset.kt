package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.InputSchema.Companion.text
import com.macedonga.visor.data.assistant.InputSchema.Property
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.IntField
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The phone's own things the model may use for the wearer. Each answer is in words for the model: [HandsetDone.failed]
 * when it did not work, with why.
 */
interface Handset {
    /**
     * Calls [who]: a contact's name, with [kind] (mobile, home, work) when the wearer said it, or a number; on WhatsApp
     * when [whatsApp].
     */
    suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone

    /** Texts [message] to [who], named as for [call]. */
    suspend fun text(who: String, kind: String, message: String): HandsetDone

    /** The last [count] calls in the phone's call log, newest first; only missed ones when [missed]. */
    suspend fun recentCalls(count: Int, missed: Boolean): HandsetDone

    /** Rings the phone so the wearer can find it, or stops it when [stop]. */
    suspend fun findPhone(stop: Boolean): HandsetDone

    /** Where the phone is: its address and coordinates. */
    suspend fun location(): HandsetDone

    /** The phone's battery, connection and sound: ringing, vibrate or silent, and Do not disturb. */
    fun status(): HandsetDone

    /** The events on the phone's calendars for [days] days from [from] days after today (0 today, 1 tomorrow). */
    suspend fun calendar(from: Int, days: Int): HandsetDone

    /** The weather now and for [days] days from today, in [place], or where the phone is when [place] is empty. */
    suspend fun weather(place: String, days: Int): HandsetDone

    /** A reminder of [what] at [at] by the wall clock, or with no time when null. */
    fun remind(what: String, at: Long?): HandsetDone

    /** The reminders not done yet. */
    fun reminders(): HandsetDone

    /** Deletes the one reminder whose words hold [what]; when several do, the answer lists them. */
    fun forgetReminder(what: String): HandsetDone
}

/**
 * What a phone action did: the words the model reads, whether it failed, and whom it was for, for the diary. [asked]:
 * nothing was done, the wearer has to choose first.
 */
data class HandsetDone(
    val text: String,
    val failed: Boolean = false,
    val subject: String = "",
    val asked: Boolean = false
)

/** [Handset] and the phone's notifications ([messaging]) as tools for the model. */
internal class HandsetTools(private val handset: Handset, private val messaging: () -> Messaging?) {

    val prompt =
        " On the phone you can also call a contact or a number with call, at once when the wearer asks, and send a " +
                "text message with send_text. messages reads the chats in the phone's notifications and reply_message answers one. " +
                "recent_calls says who called, find_phone rings the phone, location says where the wearer is, phone_status gives " +
                "the phone's battery and sound mode, calendar reads the wearer's events, weather gives the weather here or in a " +
                "place the wearer names. set_reminder, reminders and delete_reminder keep the wearer's reminders, which ring on " +
                "the phone and the glasses."

    val tools: List<ToolSpec> = listOf(
        ToolSpec(
            "call",
            "Call a contact or a number from the wearer's phone. When several contacts or numbers match, the result lists them: " +
                    "ask the wearer which, then call again. Never say a call started unless this tool says so.",
            InputSchema.of(
                "who" to text("The contact's name as the wearer said it, or a number the wearer said or a search gave."),
                "kind" to text(
                    "The number's kind, only when the wearer said it.",
                    "mobile",
                    "home",
                    "work",
                    "other"
                ),
                "app" to text(
                    "whatsapp only when the wearer asked for a WhatsApp call.",
                    "phone",
                    "whatsapp"
                ),
                required = listOf("who"),
            ),
        ),
        ToolSpec(
            "send_text",
            "Send a text message (SMS) from the wearer's phone to a contact or a number. Send the wearer's own words. When " +
                    "the recipient or the words are unclear, ask first. Never say it was sent unless this tool says so.",
            InputSchema.of(
                "to" to text("The contact's name as the wearer said it, or the number."),
                "text" to text("The message, as the wearer dictated it."),
                "kind" to text(
                    "The number's kind, only when the wearer said it.",
                    "mobile",
                    "home",
                    "work",
                    "other"
                ),
                required = listOf("to", "text"),
            ),
        ),
        ToolSpec(
            "messages",
            "Read the messages waiting in the phone's notifications (texts, WhatsApp, Telegram and other chats), newest first.",
            InputSchema.of("from" to text("A person, group or app to keep only their conversations; empty for all.")),
        ),
        ToolSpec(
            "reply_message",
            "Reply in a conversation from the phone's notifications, through its own app. Send the wearer's own words; ask " +
                    "first when they are unclear. Never say it was sent unless this tool says so.",
            InputSchema.of(
                "to" to text("The conversation's name, as messages lists it or the wearer says it."),
                "app" to text("The app, only when the wearer named it."),
                "text" to text("The reply, as the wearer dictated it."),
                required = listOf("to", "text"),
            ),
        ),
        ToolSpec(
            "recent_calls",
            "The calls in the phone's call log, newest first: who called the wearer, whom they called, and the missed ones.",
            InputSchema.of(
                "count" to Property("integer", "How many, 1 to 20; 5 when the wearer did not say."),
                "missed" to Property("boolean", "True for missed calls only."),
            ),
        ),
        ToolSpec(
            "find_phone",
            "Ring the wearer's phone loudly, even on silent, so they can find it. It stops by itself when the phone's screen turns on.",
            InputSchema.of("stop" to Property("boolean", "True to stop the ringing.")),
        ),
        ToolSpec(
            "location",
            "Where the wearer is now, from the phone: the street address and coordinates. Use it for questions about " +
                    "here, such as where am I or what is near.",
            InputSchema.of(),
        ),
        ToolSpec(
            "phone_status",
            "The phone's own battery and charging, its internet connection, and whether it rings, vibrates or is silent, with Do not disturb.",
            InputSchema.of(),
        ),
        ToolSpec(
            "calendar",
            "The events on the wearer's calendars, in time order, for today or the days they ask about.",
            InputSchema.of(
                "from" to Property(
                    "integer",
                    "The first day, in days from today: 0 today, 1 tomorrow. 0 when the wearer did not say."
                ),
                "days" to Property(
                    "integer",
                    "How many days, 1 to 14. 1 when the wearer did not say."
                ),
            ),
        ),
        ToolSpec(
            "weather",
            "The weather now, the next hours and the coming days, where the wearer is or in a place they name. Use it for " +
                    "any question about the weather, rain or temperature, rather than a web search.",
            InputSchema.of(
                "place" to text("A town or city the wearer named; empty for where the wearer is."),
                "days" to Property(
                    "integer",
                    "How many days from today, 1 to 7: 1 for today, 2 to include tomorrow. 1 when the wearer did not say."
                ),
            ),
        ),
        ToolSpec(
            "set_reminder",
            "Set a reminder for the wearer, at a time or with none. It rings on the phone and on the glasses at that time. " +
                    "Never say it is set unless this tool says so.",
            InputSchema.of(
                "text" to text("What to remind the wearer of, short, as they would read it: \"Call Anna\"."),
                "time" to text("When, by the wearer's clock, as 2026-12-20T18:30. Work out a time the wearer gave in words (in an hour, tomorrow morning) from the time now. Empty for no time."),
                required = listOf("text"),
            ),
        ),
        ToolSpec(
            "reminders",
            "The wearer's reminders not done yet, the next to ring first.",
            InputSchema.of()
        ),
        ToolSpec(
            "delete_reminder",
            "Delete one of the wearer's reminders. When several match, the result lists them: ask the wearer which.",
            InputSchema.of(
                "text" to text("Words of the reminder, as the wearer said them or reminders lists it."),
                required = listOf("text")
            ),
        ),
    )

    /** Runs [name] when it is one of these tools: what the model is told, and the diary's line for it. Null for another tool. */
    suspend fun run(name: String, input: JsonObject): Pair<ToolResult, ToolAction?>? = when (name) {
        "call" -> {
            val asked = VisorJson.decodeFromJsonElement<Call>(input)
            val who = asked.who.trim()
            if (who.isEmpty()) ToolResult("no one to call", true) to null
            else acted(
                handset.call(
                    who,
                    asked.kind.trim(),
                    asked.app.trim().equals("whatsapp", true)
                ), "Call", "call", who
            )
        }

        "send_text" -> {
            val asked = VisorJson.decodeFromJsonElement<Message>(input)
            val to = asked.to.trim()
            val message = asked.text.trim()
            when {
                to.isEmpty() -> ToolResult("no one to text", true) to null
                message.isEmpty() -> ToolResult(
                    "no message; ask the wearer what to say",
                    true
                ) to null

                else -> acted(handset.text(to, asked.kind.trim(), message), "Text", "send_text", to)
            }
        }

        "messages" -> messages(VisorJson.decodeFromJsonElement<From>(input).from.trim()) to null
        "location" -> handset.location().let { ToolResult(it.text, it.failed) to null }
        "phone_status" -> handset.status().let { ToolResult(it.text, it.failed) to null }
        "calendar" -> VisorJson.decodeFromJsonElement<Days>(input).let {
            handset.calendar(
                (it.from ?: 0).coerceIn(-7, 365),
                (it.days ?: 1).coerceIn(1, 14)
            )
        }.let {
            ToolResult(it.text, it.failed) to null
        }

        "weather" -> VisorJson.decodeFromJsonElement<Weather>(input)
            .let { handset.weather(it.place.trim(), (it.days ?: 1).coerceIn(1, 7)) }.let {
            ToolResult(it.text, it.failed) to null
        }

        "find_phone" -> {
            val stop = VisorJson.decodeFromJsonElement<Find>(input).stop
            val done = handset.findPhone(stop)
            ToolResult(done.text, done.failed) to if (stop) null else ToolAction(
                "",
                "Ring the phone",
                !done.failed,
                kind = "find_phone"
            )
        }

        "recent_calls" -> VisorJson.decodeFromJsonElement<Calls>(input)
            .let { handset.recentCalls((it.count ?: 5).coerceIn(1, 20), it.missed) }.let {
            ToolResult(it.text, it.failed) to null
        }

        "reply_message" -> {
            val asked = VisorJson.decodeFromJsonElement<Message>(input)
            val to = asked.to.trim()
            val message = asked.text.trim()
            when {
                to.isEmpty() -> ToolResult("no conversation named", true) to null
                message.isEmpty() -> ToolResult(
                    "no reply; ask the wearer what to say",
                    true
                ) to null

                else -> reply(to, asked.app.trim(), message)
            }
        }

        "set_reminder" -> {
            val asked = VisorJson.decodeFromJsonElement<Remind>(input)
            val what = asked.text.trim()
            val time = asked.time.trim()
            val at = if (time.isEmpty()) null else wallClock(time)
            when {
                what.isEmpty() -> ToolResult(
                    "nothing to remind of; ask the wearer what",
                    true
                ) to null

                time.isNotEmpty() && at == null -> ToolResult(
                    "the time \"$time\" is not understood; give it as 2026-12-20T18:30",
                    true
                ) to null

                at != null && at <= System.currentTimeMillis() -> ToolResult(
                    "that time has passed; ask the wearer when",
                    true
                ) to null

                else -> acted(handset.remind(what, at), "Reminder", "set_reminder", what)
            }
        }

        "reminders" -> handset.reminders().let { ToolResult(it.text, it.failed) to null }
        "delete_reminder" -> {
            val what = VisorJson.decodeFromJsonElement<Remind>(input).text.trim()
            if (what.isEmpty()) ToolResult("no reminder named", true) to null
            else acted(handset.forgetReminder(what), "Deleted reminder", "delete_reminder", what)
        }

        else -> null
    }

    private fun messages(from: String): ToolResult {
        val phone = messaging() ?: return ToolResult(NO_LISTENER, true)
        val chats = phone.chats().filter { from.isEmpty() || matches(it, from) }
        if (chats.isEmpty()) {
            return ToolResult(
                if (from.isEmpty()) "No messages in the phone's notifications." else "No messages from $from in the phone's notifications.",
                false
            )
        }
        return ToolResult(chats.joinToString("\n") { chat ->
            val c = chat.conversation
            "[${c.app}] ${c.sender}${if (chat.group) " (group)" else ""}${if (chat.canReply) "" else " (no reply from here)"}: " +
                    chat.lines.joinToString(" / ") { "${clock(it.time)} ${it.sender.ifEmpty { "the wearer" }}: ${it.text}" }
        }, false)
    }

    private fun reply(to: String, app: String, message: String): Pair<ToolResult, ToolAction?> {
        val phone = messaging() ?: return ToolResult(NO_LISTENER, true) to null
        val found = phone.chats().filter {
            matches(
                it,
                to
            ) && (app.isEmpty() || plain(it.conversation.app).contains(plain(app)))
        }
        val chat = found.singleOrNull()
            ?: found.singleOrNull { plain(it.conversation.sender) == plain(to) }
            ?: return if (found.isEmpty()) {
                ToolResult(
                    "No conversation with $to in the phone's notifications. For a text message, use send_text.",
                    false
                ) to null
            } else {
                ToolResult(
                    "Several conversations match: ${found.joinToString("; ") { "${it.conversation.sender} on ${it.conversation.app}" }}. Ask the wearer which one.",
                    false
                ) to null
            }
        val c = chat.conversation
        if (!chat.canReply) return ToolResult(
            "${c.app} takes no reply from its notification.",
            true
        ) to null
        val why = phone.reply(c, message)
        val ok = why == null
        return ToolResult(
            if (ok) "Sent to ${c.sender} on ${c.app}: \"$message\"." else "The reply to ${c.sender} did not go: $why.",
            !ok
        ) to
                ToolAction(
                    "",
                    "Reply · ${c.sender}",
                    ok,
                    kind = "reply_message",
                    subject = c.sender
                )
    }

    /** A conversation named [what]: by its name, a sender in it, or its app. */
    private fun matches(chat: PhoneChat, what: String): Boolean {
        val w = plain(what)
        return plain(chat.conversation.sender).contains(w) || plain(chat.conversation.app).contains(
            w
        ) ||
                chat.lines.any { plain(it.sender).contains(w) }
    }

    /** The result, and the diary's line "[what] · whom" for an action that went or failed; none when the wearer has to choose. */
    private fun acted(
        done: HandsetDone,
        what: String,
        kind: String,
        asked: String
    ): Pair<ToolResult, ToolAction?> {
        if (done.asked) return ToolResult(done.text, false) to null
        val whom = done.subject.ifEmpty { asked }
        return ToolResult(done.text, done.failed) to ToolAction(
            "",
            "$what · $whom",
            !done.failed,
            kind = kind,
            subject = whom
        )
    }

    private companion object {
        const val NO_LISTENER =
            "Visor cannot see the phone's notifications. Tell the wearer to allow Notification access in Visor, " +
                    "Settings > Phone access."

        /** A time the model wrote, by the phone's clock: date and time, with or without seconds, a T or a space between. */
        fun wallClock(time: String): Long? {
            val t = time.replace(' ', 'T')
            // With an offset or a Z, the time is that zone's; without, the phone's.
            return runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching {
                    LocalDateTime.parse(t).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrNull()
        }

        fun plain(s: String) =
            Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
                .lowercase()

        /** "14:02" today, else "Mon 9 Nov 14:02". */
        fun clock(time: Long): String {
            val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
            val pattern = if (at.toLocalDate() == LocalDate.now()) "HH:mm" else "EEE d MMM HH:mm"
            return at.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH))
        }
    }

    // What the model writes for each tool.
    @Serializable
    private class Call(
        @Serializable(LooseString::class) val who: String = "",
        @Serializable(LooseString::class) val kind: String = "",
        @Serializable(LooseString::class) val app: String = "",
    )

    @Serializable
    private class Message(
        @Serializable(LooseString::class) val to: String = "",
        @Serializable(LooseString::class) val text: String = "",
        @Serializable(LooseString::class) val kind: String = "",
        @Serializable(LooseString::class) val app: String = "",
    )

    @Serializable
    private class From(@Serializable(LooseString::class) val from: String = "")

    @Serializable
    private class Calls(
        val count: IntField = null,
        @Serializable(LooseBoolean::class) val missed: Boolean = false
    )

    @Serializable
    private class Find(@Serializable(LooseBoolean::class) val stop: Boolean = false)

    @Serializable
    private class Days(val from: IntField = null, val days: IntField = null)

    @Serializable
    private class Remind(
        @Serializable(LooseString::class) val text: String = "",
        @Serializable(LooseString::class) val time: String = ""
    )

    @Serializable
    private class Weather(
        @Serializable(LooseString::class) val place: String = "",
        val days: IntField = null
    )
}
