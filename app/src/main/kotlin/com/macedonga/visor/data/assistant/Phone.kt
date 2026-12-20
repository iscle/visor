package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.InputSchema.Companion.text
import com.macedonga.visor.domain.model.assistant.MediaControl
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * What the phone does for the wearer, as the Meta app does for the glasses: directions in the map app, and the music
 * that plays on the phone.
 */
interface Phone {
    /** Directions to [destination], by [mode] (driving, walking, bicycling, transit, or empty), in the map app. */
    suspend fun directions(destination: String, mode: String): PhoneDone

    /** [query] in the music app named [app], or in the one the wearer uses when [app] is empty; an empty query plays anything. */
    suspend fun play(query: String, app: String): PhoneDone

    suspend fun control(control: MediaControl): PhoneDone

    fun nowPlaying(): NowPlaying
}

/**
 * The app an action used, and why it did not work if it did not. [opened]: the app is open on the phone for it;
 * [tapToOpen]: it waits in a notification. [playing]: what plays now, when known. [gaveUp]: the step that did not work
 * before the app was opened instead, as a clause.
 */
data class PhoneDone(
    val app: String,
    val failure: String? = null,
    val opened: Boolean = false,
    val tapToOpen: Boolean = false,
    val playing: String = "",
    val gaveUp: String = "",
) {
    /** The line in the diary for [control] done in this app. */
    fun action(control: MediaControl) =
        ToolAction(app, control.what, failure == null, kind = control.name.lowercase())
}

/** What plays on the phone, or [unknown] with the reason nothing is known. */
data class NowPlaying(
    val app: String = "",
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val unknown: String? = null
)

/** [Phone] as tools for the model. */
internal class PhoneTools(private val phone: Phone) {

    val prompt =
        " You can also act on the wearer's phone: directions opens the route to a place in the map app, play_media " +
                "plays music, podcasts or radio in a phone app, media_control pauses, resumes or skips what plays, now_playing " +
                "says what plays. Use them whenever the wearer asks for these, without asking first; say it was done only when the " +
                "tool says so."

    val tools: List<ToolSpec> = listOf(
        ToolSpec(
            "directions",
            "Open the route to a place in the phone's map app, ready for the wearer to start.",
            InputSchema.of(
                "destination" to text("The place as precisely as known: a name with its town, or an address."),
                "mode" to text(
                    "Only when the wearer says how they travel.",
                    "driving",
                    "walking",
                    "bicycling",
                    "transit"
                ),
                required = listOf("destination"),
            ),
        ),
        ToolSpec(
            "play_media",
            "Play music, a podcast or radio in a phone app. A request to play or turn on music with no title is media_control resume when something is paused, else play_media with an empty query. Never say it plays without calling this tool; say only what its result says.",
            InputSchema.of(
                "query" to text("What to play as the wearer asked for it: a song, artist, album, playlist, genre, podcast or station. Empty for anything."),
                "app" to text("The app the wearer named; empty for the one they use."),
                required = listOf("query"),
            ),
        ),
        ToolSpec(
            "media_control",
            "Pause, resume, skip or stop what plays on the phone. A request to play or turn on music with no title is resume, when music is paused. Never say it is done without calling this tool; say only what its result says.",
            InputSchema.of(
                "action" to text(
                    "What to do.",
                    *MediaControl.entries.map { it.name.lowercase() }.toTypedArray()
                ), required = listOf("action")
            ),
        ),
        ToolSpec("now_playing", "What plays on the phone now.", InputSchema.of()),
    )

    /** Runs [name] when it is one of these tools: what the model is told, and the diary's line for it. Null for another tool. */
    suspend fun run(name: String, input: JsonObject): Pair<ToolResult, ToolAction?>? = when (name) {
        "directions" -> {
            val asked = VisorJson.decodeFromJsonElement<Directions>(input)
            val to = asked.destination.trim()
            if (to.isEmpty()) ToolResult("no destination", true) to null
            else phone.directions(to, asked.mode.trim()).let { done ->
                told(done) {
                    if (it.tapToOpen) "The route to $to waits in a notification on the phone; tapping it opens ${it.app.ifEmpty { "the map app" }}."
                    else "The route to $to is open in ${it.app.ifEmpty { "the map app" }} on the phone; the wearer starts it there."
                } to ToolAction(
                    done.app,
                    "Directions · $to",
                    done.failure == null && !done.tapToOpen,
                    kind = "directions",
                    subject = to
                )
            }
        }

        "play_media" -> {
            val asked = VisorJson.decodeFromJsonElement<Play>(input)
            val query = asked.query.trim()
            phone.play(query, asked.app.trim()).let { done ->
                // Which step gave up, for the answer to say.
                val why = done.gaveUp.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
                told(done) {
                    when {
                        // The negative first: a small model reads "open on the search" as "playing".
                        it.tapToOpen -> "Nothing is playing yet$why. ${it.app} needs a tap: a notification on the phone opens it on the search."
                        it.opened -> "Nothing is playing yet$why. ${it.app} is open on the phone on the search; the wearer picks the song there."
                        it.playing.isNotEmpty() -> "Playing in ${it.app}: ${it.playing}."
                        else -> "Playing in ${it.app}."
                    }
                } to ToolAction(
                    done.app,
                    if (query.isEmpty()) "Play" else "Play · $query",
                    done.failure == null && !done.opened && !done.tapToOpen,
                    kind = "play_media",
                    subject = query,
                )
            }
        }

        "media_control" -> {
            val action = VisorJson.decodeFromJsonElement<Control>(input).action.trim()
            val control =
                MediaControl.entries.firstOrNull { it.name.equals(action, ignoreCase = true) }
            if (control == null) ToolResult("unknown action", true) to null
            else phone.control(control)
                .let { done -> told(done) { "Done: ${control.done}." } to done.action(control) }
        }

        "now_playing" -> phone.nowPlaying().let { now ->
            val text =
                now.unknown ?: (if (now.playing) "Playing" else "Paused") + " in ${now.app}: " +
                now.title.ifEmpty { "an untitled item" } + if (now.artist.isNotEmpty()) " by ${now.artist}" else ""
            ToolResult(text, false) to null
        }

        else -> null
    }

    private fun told(done: PhoneDone, ok: (PhoneDone) -> String) =
        if (done.failure != null) ToolResult(
            "It did not work: ${
                listOf(
                    done.gaveUp,
                    done.failure
                ).filter { it.isNotEmpty() }.joinToString("; ")
            }.", true
        )
        else ToolResult(ok(done), false)

    // What the model writes for each tool.
    @Serializable
    private class Directions(
        @Serializable(LooseString::class) val destination: String = "",
        @Serializable(LooseString::class) val mode: String = ""
    )

    @Serializable
    private class Play(
        @Serializable(LooseString::class) val query: String = "",
        @Serializable(LooseString::class) val app: String = ""
    )

    @Serializable
    private class Control(@Serializable(LooseString::class) val action: String = "")
}
