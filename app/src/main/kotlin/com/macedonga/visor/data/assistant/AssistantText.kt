package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.glasses.protocol.Thrift

/** The text of [name] in the glasses' slot map (field 26): each slot is a list of {1 name, 4 text, 5 start, 6 end}. */
internal fun Any?.slot(name: String): String =
    ((this as? Map<*, *>)?.get(name) as? List<*>)?.firstOrNull().asStruct()[4].asText().trim()

internal fun String.isUuid() = length == 36 && count { it == '-' } == 4

/** Letters and digits only, lower case: typed text and the glasses' words for it compare equal. */
internal fun String.plain() = filter(Char::isLetterOrDigit).lowercase()

/** The first bytes, in hex, for the log. */
internal fun ByteArray.hexHead(): String = toHexString(0, minOf(24, size))

internal fun Throwable.why() = message ?: this::class.simpleName.orEmpty()

/** A Thrift struct in one line: scalars and short strings shown, structs by their field ids. */
internal fun ByteArray.protoText(): String {
    val f = runCatching { Thrift().loads(this@protoText) }.getOrNull() ?: return hexHead()
    return f.describeRead()
}

/** Every value, nested, for reading what the glasses' understanding carries. */
internal fun Any?.deepText(depth: Int = 0): String = when {
    depth > 6 -> "…"
    this is Map<*, *> -> entries.joinToString(", ", "{", "}") { (k, v) -> "$k=${v.deepText(depth + 1)}" }
    this is List<*> -> joinToString(", ", "[", "]") { it.deepText(depth + 1) }
    this is String -> "\"" + take(120) + "\""
    this is ByteArray -> runCatching { Thrift().loads(this).deepText(depth + 1) }.getOrElse { "${size}B" }
    else -> toString()
}

internal fun Any?.describeRead(): String {
    val f = asStruct()
    return f.entries.joinToString(" ", "{", "}") { (k, v) ->
        k.toString() + "=" + when (v) {
            is String -> if (v.isUuid()) "uuid" else "\"" + v.take(40) + "\""
            is Map<*, *> -> "{" + v.keys.joinToString(",") + "}"
            is List<*> -> "[${v.size}]"
            is ByteArray -> "${v.size}B"
            else -> v.toString()
        }
    }
}
