package com.macedonga.visor.json

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.fail

/**
 * JSON the app produced, against a file in src/test/resources/golden. The same means: the same keys, a null told from an
 * absent key, a string from a number, a number by its text (1 is not 1.0), arrays in order. Key order counts only under
 * "properties" (a model fills in a tool's arguments in that order), or everywhere with [check]'s ordered.
 *
 * VISOR_RECORD_GOLDEN=1 in the environment writes the files instead (with Gradle's --rerun); nothing else does. Read the diff
 * before committing.
 */
object Golden {
    private val recording = System.getenv("VISOR_RECORD_GOLDEN") == "1"
    private val pretty = Json { prettyPrint = true }
    private const val SHARED = "golden:"
    private const val SHARE_OVER = 800
    private val SHARED_KEYS = setOf("tools", "functionDeclarations")

    fun parse(json: String): JsonElement = Json.parseToJsonElement(json)

    fun check(name: String, json: String, ordered: Boolean = false, normalise: (JsonElement) -> JsonElement = { it }) =
        check(name, parse(json), ordered, normalise)

    fun check(name: String, actual: JsonElement, ordered: Boolean = false, normalise: (JsonElement) -> JsonElement = { it }) {
        val now = normalise(actual)
        if (recording) return write(name, share(now, null))
        val want = read(name) ?: return fail("no golden $name; the app made:\n${pretty.encodeToString(JsonElement.serializer(), now)}")
        difference(want, now, "$", ordered)?.let { fail("$name: $it\n--- the app made:\n${pretty.encodeToString(JsonElement.serializer(), now)}") }
    }

    /** [actual] against JSON written in the test itself, by the same rules. */
    fun same(want: String, actual: String, ordered: Boolean = false, normalise: (JsonElement) -> JsonElement = { it }) {
        difference(parse(want), normalise(parse(actual)), "$", ordered)?.let { fail("$it\n--- the app made:\n$actual") }
    }

    /** Where the two part, or null. */
    private fun difference(want: JsonElement, now: JsonElement, at: String, ordered: Boolean): String? {
        if (want is JsonPrimitive && want.isString && want.content.startsWith(SHARED)) {
            val shared = read(want.content.removePrefix(SHARED)) ?: return "$at: no golden ${want.content}"
            return difference(shared, now, "$at(${want.content})", ordered)
        }
        return when {
            want is JsonObject && now is JsonObject -> {
                (want.keys - now.keys).firstOrNull()?.let { return "$at.$it is missing" }
                (now.keys - want.keys).firstOrNull()?.let { return "$at.$it is new: ${now[it]}" }
                if ((ordered || at.endsWith(".properties")) && want.keys.toList() != now.keys.toList()) return "$at has its keys as ${now.keys}, not ${want.keys}"
                want.keys.firstNotNullOfOrNull { difference(want.getValue(it), now.getValue(it), "$at.$it", ordered) }
            }
            want is JsonArray && now is JsonArray ->
                if (want.size != now.size) "$at has ${now.size} elements, not ${want.size}"
                else want.indices.firstNotNullOfOrNull { difference(want[it], now[it], "$at[$it]", ordered) }
            want is JsonNull || now is JsonNull -> if (want is JsonNull && now is JsonNull) null else "$at is $now, not $want"
            want is JsonPrimitive && now is JsonPrimitive ->
                if (want.isString == now.isString && want.content == now.content) null else "$at is $now, not $want"
            else -> "$at is $now, not $want"
        }
    }

    /** Golden [name] as something to feed the app. */
    fun text(name: String): String = resolve(checkNotNull(read(name)) { "no golden $name" }).toString()

    private fun resolve(json: JsonElement): JsonElement = when {
        json is JsonObject -> JsonObject(json.mapValues { resolve(it.value) })
        json is JsonArray -> JsonArray(json.map(::resolve))
        json is JsonPrimitive && json.isString && json.content.startsWith(SHARED) -> read(json.content.removePrefix(SHARED))!!
        else -> json
    }

    private fun read(name: String): JsonElement? =
        Golden::class.java.classLoader!!.getResource("golden/$name.json")?.readText()?.let(::parse)

    private fun write(name: String, json: JsonElement) {
        // Gradle runs unit tests in the module's directory.
        val file = File("src/test/resources/golden/$name.json")
        check(File("src/test/resources").isDirectory) { "not in the module: ${File("").absolutePath}" }
        file.parentFile!!.mkdirs()
        // A long list gets a line for each element.
        val text = if (json is JsonArray && json.size > 100) json.joinToString(",\n", "[\n", "\n]") else pretty.encodeToString(JsonElement.serializer(), json)
        file.writeText(text + "\n")
        println("recorded golden $name")
    }

    /** Tool lists and prompts come back in many requests: kept once, under a name made from what they say. */
    private fun share(json: JsonElement, key: String?): JsonElement {
        val text = json.toString()
        val long = text.length > SHARE_OVER && (json is JsonPrimitive || (json is JsonArray && key in SHARED_KEYS))
        if (long) {
            val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
            val name = "shared/" + (if (json is JsonArray) key else "text") + "-$hash"
            write(name, json)
            return JsonPrimitive(SHARED + name)
        }
        return when (json) {
            is JsonObject -> JsonObject(json.mapValues { (k, v) -> share(v, k) })
            is JsonArray -> JsonArray(json.map { share(it, null) })
            else -> json
        }
    }

    // --- normalising ---------------------------------------------------------

    /** Every string (not key) through [change]. */
    fun strings(json: JsonElement, change: (String) -> String): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { strings(it.value, change) })
        is JsonArray -> JsonArray(json.map { strings(it, change) })
        is JsonPrimitive -> if (json.isString) JsonPrimitive(change(json.content)) else json
    }

    /** The value of every key named [key], put as "<[key]>" once it fits [shape]: a string's text, or a number's. */
    fun hide(json: JsonElement, key: String, shape: Regex): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { (k, v) ->
            if (k != key) hide(v, key, shape) else {
                check(v is JsonPrimitive && shape.matches(v.content)) { "$key is not as expected: $v" }
                JsonPrimitive(if (v.isString) "<$key>" else "<$key, a number>")
            }
        })
        is JsonArray -> JsonArray(json.map { hide(it, key, shape) })
        else -> json
    }

    /**
     * The string under [key], itself JSON that a machine reads: shown as what it holds, so that only its meaning counts
     * ("\/" and "/" are the same there).
     */
    fun unfold(json: JsonElement, vararg key: String): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { (k, v) ->
            if (k in key && v is JsonPrimitive && v.isString) JsonObject(mapOf("JSON in a string" to unfold(parse(v.content), *key))) else unfold(v, *key)
        })
        is JsonArray -> JsonArray(json.map { unfold(it, *key) })
        else -> json
    }

    private val CLOCK = Regex(" It is [A-Z][a-z]+day \\d{1,2} [A-Z][a-z]+ \\d{4}, \\d\\d:\\d\\d\\.")

    /** The one part of the system prompt that moves. */
    fun clock(json: JsonElement): JsonElement = strings(json) { it.replace(CLOCK, " It is <now>.") }

    val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    val MILLIS = Regex("1\\d{12}")
    val INSTANT = Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?Z")
}
