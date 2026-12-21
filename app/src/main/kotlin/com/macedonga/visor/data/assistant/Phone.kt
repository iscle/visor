package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.InputSchema.Companion.text
import com.macedonga.visor.domain.model.assistant.ActionKind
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

/** What an action did, in [app], the app it used. [gaveUp]: the step that did not work before the app was opened instead, as a clause. */
sealed interface PhoneDone {
    val app: String

    /** Done without opening the app; [playing] is what plays now, when known. */
    data class Played(override val app: String, val playing: String = "") : PhoneDone

    /** The app is open on the phone for it. */
    data class Opened(override val app: String, val gaveUp: String = "") : PhoneDone

    /** It waits in a notification that opens the app. */
    data class TapToOpen(override val app: String, val gaveUp: String = "") : PhoneDone

    data class Failed(override val app: String, val why: String, val gaveUp: String = "") : PhoneDone

    /** The line in the diary for [control] done in this app. */
    fun action(control: MediaControl) = ToolAction(app, control.what, this !is Failed, kind = ActionKind.Media(control))
}

/** What plays on the phone, or why nothing is known. */
sealed interface NowPlaying {
    data class Known(val app: String, val title: String, val artist: String, val playing: Boolean) : NowPlaying
    data class Unknown(val reason: String) : NowPlaying
}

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

    /** Runs [name] when it is one of these tools. Null for another tool. */
    suspend fun run(name: String, input: JsonObject): ToolRun? = when (name) {
        "directions" -> {
            val asked = VisorJson.decodeFromJsonElement<Directions>(input)
            val to = asked.destination.trim()
            if (to.isEmpty()) ToolRun(ToolResult("no destination", true))
            else phone.directions(to, asked.mode.trim()).let { done ->
                val maps = done.app.ifEmpty { "the map app" }
                ToolRun(
                    when (done) {
                        is PhoneDone.Failed -> told(done)
                        is PhoneDone.TapToOpen -> ToolResult("The route to $to waits in a notification on the phone; tapping it opens $maps.", false)
                        is PhoneDone.Opened, is PhoneDone.Played ->
                            ToolResult("The route to $to is open in $maps on the phone; the wearer starts it there.", false)
                    },
                    ToolAction(
                        done.app,
                        "Directions · $to",
                        when (done) {
                            is PhoneDone.Opened, is PhoneDone.Played -> true
                            is PhoneDone.TapToOpen, is PhoneDone.Failed -> false
                        },
                        kind = ActionKind.Directions,
                        subject = to
                    ),
                )
            }
        }

        "play_media" -> {
            val asked = VisorJson.decodeFromJsonElement<Play>(input)
            val query = asked.query.trim()
            phone.play(query, asked.app.trim()).let { done ->
                ToolRun(
                    when (done) {
                        is PhoneDone.Failed -> told(done)
                        // The negative first: a small model reads "open on the search" as "playing".
                        is PhoneDone.TapToOpen -> ToolResult(
                            "Nothing is playing yet${because(done.gaveUp)}. ${done.app} needs a tap: a notification on the phone opens it on the search.",
                            false
                        )
                        is PhoneDone.Opened -> ToolResult(
                            "Nothing is playing yet${because(done.gaveUp)}. ${done.app} is open on the phone on the search; the wearer picks the song there.",
                            false
                        )
                        is PhoneDone.Played -> ToolResult(
                            if (done.playing.isNotEmpty()) "Playing in ${done.app}: ${done.playing}." else "Playing in ${done.app}.",
                            false
                        )
                    },
                    ToolAction(
                        done.app,
                        if (query.isEmpty()) "Play" else "Play · $query",
                        done is PhoneDone.Played,
                        kind = ActionKind.PlayMedia,
                        subject = query,
                    ),
                )
            }
        }

        "media_control" -> {
            val action = VisorJson.decodeFromJsonElement<Control>(input).action.trim()
            val control =
                MediaControl.entries.firstOrNull { it.name.equals(action, ignoreCase = true) }
            if (control == null) ToolRun(ToolResult("unknown action", true))
            else phone.control(control).let { done ->
                ToolRun(
                    when (done) {
                        is PhoneDone.Failed -> told(done)
                        is PhoneDone.Played, is PhoneDone.Opened, is PhoneDone.TapToOpen -> ToolResult("Done: ${control.done}.", false)
                    },
                    done.action(control),
                )
            }
        }

        "now_playing" -> ToolRun(
            ToolResult(
                when (val now = phone.nowPlaying()) {
                    is NowPlaying.Unknown -> now.reason
                    is NowPlaying.Known -> (if (now.playing) "Playing" else "Paused") + " in ${now.app}: " +
                        now.title.ifEmpty { "an untitled item" } + if (now.artist.isNotEmpty()) " by ${now.artist}" else ""
                },
                false
            )
        )

        else -> null
    }

    private fun told(done: PhoneDone.Failed) =
        ToolResult("It did not work: ${listOf(done.gaveUp, done.why).filter { it.isNotEmpty() }.joinToString("; ")}.", true)

    /** Which step gave up, for the answer to say. */
    private fun because(gaveUp: String) = if (gaveUp.isEmpty()) "" else ": $gaveUp"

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
