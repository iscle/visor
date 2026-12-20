package com.macedonga.visor.data.glasses.settings

import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.util.VisorJson
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

internal fun loadSpecs(): Map<String, SettingSpec> {
    val stream = GlassesSettings::class.java.getResourceAsStream("settings_ui.json") ?: return emptyMap()
    val catalogue = VisorJson.decodeFromString<List<JsonElement>>(stream.bufferedReader().use { it.readText() })
    return catalogue.map(::parseSpec).associateBy { it.key }
}

private fun parseSpec(json: JsonElement): SettingSpec = VisorJson.decodeFromJsonElement(translated(json, Locale.getDefault().language))

/** What the catalogue has once per language. */
private val TEXTS = listOf("label", "note", "detail")

/**
 * [json] with its texts as the phone's language has them: the Meta app's own translation where the catalogue has one
 * ("label_it"), else the English. An empty text is none.
 */
private fun translated(json: JsonElement, language: String): JsonElement = when (json) {
    is JsonObject -> JsonObject(
        json.filterKeys { it !in TEXTS }.mapValues { translated(it.value, language) } + TEXTS.mapNotNull { name ->
            listOf("${name}_$language", name).firstOrNull { !(json[it] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty() }?.let { name to json.getValue(it) }
        },
    )
    is JsonArray -> JsonArray(json.map { translated(it, language) })
    is JsonPrimitive -> json
}
