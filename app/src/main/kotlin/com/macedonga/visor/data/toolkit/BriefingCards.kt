@file:OptIn(KitInternal::class)

package com.macedonga.visor.data.toolkit

import android.content.Context
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Layout
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The cards apps keep on the Display home's Briefing panel, after Meta's own. They stay until the app removes them, so
 * the Briefing shows them whether or not the app runs. [com.macedonga.visor.data.webapps.Panels] serves them.
 */
@Singleton
class BriefingCards @Inject constructor(@ApplicationContext context: Context, private val datLayout: DatLayout) {

    /**
     * One card: [payload] is its Bloks JSON, [icon] its icon in the Briefing's list of cards, [detail] the Bloks tree of
     * the view a click on it opens, if any.
     */
    class Card(
        val app: String,
        val id: String,
        val name: String,
        val icon: String,
        val payload: String,
        val detail: String?
    ) {
        /** The id the Display knows the card by: plain letters, as it goes inside the Briefing's own scripts. */
        val key: String get() = keyOf(app, id)

        val detailHash: String get() = md5(detail.orEmpty())
    }

    /** The card the Display knows as [key]. */
    fun byKey(key: String): Card? = _all.value.firstOrNull { it.key == key }

    /** A click in a card's detail: the card, the element's id, and when. */
    class Click(val card: Card, val id: String, val time: Long)

    private val _clicks = MutableSharedFlow<Click>(extraBufferCapacity = 16)

    /** The clicks in the cards' details, as the Briefing sends them. */
    val clicks: SharedFlow<Click> = _clicks.asSharedFlow()

    /** Passes on a click on [id] in the detail of the card the Display knows as [key]; false for no such card. */
    fun click(key: String, id: String): Boolean {
        val card = byKey(key) ?: return false
        return _clicks.tryEmit(Click(card, id, System.currentTimeMillis()))
    }

    private val file = File(context.filesDir, "briefing_cards.json")
    private val _all = MutableStateFlow(read())

    val all: StateFlow<List<Card>> = _all.asStateFlow()

    /** Puts [app]'s card [id] on the Briefing, or replaces it. */
    @Synchronized
    fun set(app: String, id: String, name: String, icon: String, layout: Layout, detail: Layout?) {
        val card = Card(
            app,
            id,
            name,
            icon,
            datLayout.briefing(layout),
            detail?.let { datLayout.detail(it, keyOf(app, id)) })
        _all.update { cards -> cards.filterNot { it.app == app && it.id == id } + card }
        write()
    }

    /** Takes [app]'s card [id] off the Briefing; true when there was one. */
    @Synchronized
    fun remove(app: String, id: String): Boolean {
        val before = _all.value
        _all.update { cards -> cards.filterNot { it.app == app && it.id == id } }
        write()
        return before.size != _all.value.size
    }

    private fun read(): List<Card> = runCatching {
        VisorJson.decodeFromString(STORED, file.readText())
            .map { Card(it.app, it.id, it.name, it.icon, it.payload, it.detail.ifEmpty { null }) }
    }.getOrDefault(emptyList())

    private fun write() {
        file.writeText(
            VisorJson.encodeToString(
                STORED,
                _all.value.map {
                    Stored(
                        it.app,
                        it.id,
                        it.name,
                        it.icon,
                        it.payload,
                        it.detail.orEmpty()
                    )
                })
        )
    }

    /** A card in the file; [detail] is empty for none. */
    @Serializable
    private class Stored(
        @Serializable(LooseString::class) val app: String,
        @Serializable(LooseString::class) val id: String,
        @Serializable(LooseString::class) val name: String,
        @Serializable(LooseString::class) val icon: String,
        @Serializable(LooseString::class) val payload: String,
        @Serializable(LooseString::class) val detail: String = "",
    )

    private companion object {
        val STORED = LooseList(Stored.serializer())
    }
}

/** Bloks as the Display takes it, `{"layout": {"bloks_payload": {...}}}`: a screen has a [BloksPayload.tree], an action an [BloksPayload.action]. */
@Serializable
internal class BloksScreen(val layout: BloksLayout) {
    constructor(payload: BloksPayload) : this(BloksLayout(payload))
}

@Serializable
internal class BloksLayout(@SerialName("bloks_payload") val payload: BloksPayload)

/** [tree] is one component, `{style: {key: value}}`. */
@Serializable
internal data class BloksPayload(
    val data: JsonElement? = null,
    val tree: JsonObject? = null,
    val ft: JsonElement? = null,
    val action: String? = null
)

private fun keyOf(app: String, id: String) = "app_" + md5("$app/$id").take(16)

private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.encodeToByteArray())
    .joinToString("") { "%02x".format(it) }
