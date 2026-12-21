package com.macedonga.visor.domain.model.settings

import kotlinx.serialization.json.JsonElement

/** A MobileConfig param's type, as the params map gives it in three bits. */
enum class McType(val code: Int) {
    BOOL(1),
    INT64(2),
    STRING(3),
    DOUBLE(4),

    /** Any other code. No table takes such a param, and nothing writes the code back, so it is not kept. */
    UNKNOWN(0),
    ;

    companion object {
        fun of(code: Int): McType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** A MobileConfig value, as the glasses' values file holds it or as Visor writes it. */
sealed interface McValue {
    data class Bool(val value: Boolean) : McValue
    data class Int64(val value: Long) : McValue
    data class Real(val value: Double) : McValue
    data class Text(val value: String) : McValue

    /** An entry that is no plain value (a list, an object): no table takes it, the values file keeps it. */
    data class Raw(val json: JsonElement) : McValue

    /** The value as it has always been shown: true, 60, 1.5, the text itself, the JSON. */
    val text: String
        get() = when (this) {
            is Bool -> value.toString()
            is Int64 -> value.toString()
            is Real -> value.toString()
            is Text -> value
            is Raw -> json.toString()
        }

    /** A number as a whole one, a double cut toward zero; null for any other. */
    val long: Long?
        get() = when (this) {
            is Int64 -> value
            is Real -> value.toLong()
            is Bool, is Text, is Raw -> null
        }

    /** Whether it reads as [want]: 1 and 1.0, "TRUE" and true. */
    fun matches(want: McValue): Boolean = when (want) {
        is Bool -> this == want || text.equals(want.text, ignoreCase = true)
        is Int64, is Real -> number()?.let { it == want.number() } == true || text == want.text
        is Text, is Raw -> text == want.text
    }

    private fun number(): Double? = when (this) {
        is Int64 -> value.toDouble()
        is Real -> value
        is Bool, is Text, is Raw -> null
    }
}
