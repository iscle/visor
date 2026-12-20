package com.macedonga.visor.data.display

import android.content.Context
import com.macedonga.visor.domain.model.display.CaptionLine
import com.macedonga.visor.domain.model.display.SavedCaptions
import com.macedonga.visor.domain.repository.display.TranscriptRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The last sessions' turns, kept in the app's files so a transcript can still be shared after the app restarts. */
@Singleton
class CaptionTranscripts @Inject constructor(
    @ApplicationContext context: Context,
    captions: Captions
) : TranscriptRepository {
    private val file = File(context.filesDir, "captions_transcripts.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _saved = MutableStateFlow<List<SavedCaptions>>(emptyList())
    override val saved: StateFlow<List<SavedCaptions>> = _saved.asStateFlow()

    init {
        scope.launch {
            _saved.value = read()
            captions.state.map { it.session to it.lines }.distinctUntilChanged().conflate()
                .collect { (session, lines) ->
                    if (lines.isEmpty()) return@collect
                    val kept = (_saved.value.filter { it.session != session } + SavedCaptions(
                        session,
                        lines
                    )).sortedBy { it.session }.takeLast(SESSIONS)
                    _saved.value = kept
                    write(kept)
                    // Turns change word by word: the newest is written once this pause is over.
                    delay(WRITE_EVERY_MS)
                }
        }
    }

    private fun read(): List<SavedCaptions> = runCatching {
        VisorJson.decodeFromString(STORED, file.readText()).filter { it.lines.isNotEmpty() }
            .map { s ->
                SavedCaptions(
                    s.session,
                    s.lines.map { CaptionLine(it.id, it.text, it.source, true, it.time) })
            }
    }.getOrDefault(emptyList())

    private fun write(sessions: List<SavedCaptions>) {
        val all = sessions.map { s ->
            Session(
                s.session,
                s.lines.map { Line(it.id, it.text, it.time, it.source) })
        }
        runCatching {
            val part = File(file.path + ".part")
            part.writeText(VisorJson.encodeToString(STORED, all))
            part.renameTo(file)
        }
    }

    @Serializable
    private class Session(
        @Serializable(LooseLong::class) val session: Long,
        @Serializable(LooseList::class) val lines: List<Line>
    )

    @Serializable
    private class Line(
        @Serializable(LooseString::class) val id: String,
        @Serializable(LooseString::class) val text: String,
        @Serializable(LooseLong::class) val time: Long,
        @Serializable(LooseString::class) val source: String? = null,
    )

    private companion object {
        val STORED = LooseList(Session.serializer())
        const val SESSIONS = 2
        const val WRITE_EVERY_MS = 3_000L
    }
}
