package com.macedonga.visor.domain.model.settings

import com.macedonga.visor.domain.util.SureLong
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** How a setting is shown and what it accepts, from the firmware and Meta app mapping in settings_ui.json. */
@Serializable
data class SettingSpec(
    val key: String,
    val label: String,
    val note: String?,
    val group: String,
    @Serializable(ControlSerializer::class) val control: Control,
    // The key says "disabled" and the label is the positive form, so the switch shows the opposite.
    val invert: Boolean = false,
    val confidence: String = "low",
    // Meta product ids the Meta app shows this on (null: all), and ones it never does.
    val products: Set<Int>? = null,
    @SerialName("not_products") val notProducts: Set<Int> = emptySet(),
    /** What the setting does, in a line for the wearer: shown under its row. [note] is the engineering page's. */
    val about: String? = null,
    /** Nothing on the glasses or in Visor acts on it, as the firmware and Meta's app show: never offered. */
    val inert: Boolean = false,
) {
    /** Whether the Meta app offers this on [product] and something acts on it; anything goes while the product is unknown. */
    fun offeredOn(product: Int?) = !inert && offered(products, notProducts, product)

    /** The value as a person reads it: the option's name, or a number with its unit. */
    fun display(value: String, words: DisplayWords): String {
        val v = value.trim()
        return when (val c = control) {
            Control.Toggle -> if (v.asBool() != invert) words.on else words.off
            // A short spec line ("3K at 30fps") says more than its title ("High resolution").
            is Control.Choice -> c.options.firstOrNull { it.value == v }?.let { o -> o.detail?.takeIf { it.length <= 24 } ?: o.label } ?: v.ifEmpty { words.notSet }
            is Control.Range -> v.toDoubleOrNull()?.let { it.numberText() + c.unit.unitSuffix() } ?: v
            is Control.Number -> v.toDoubleOrNull()?.let { it.numberText() + c.unit.unitSuffix() } ?: v
            Control.Locale -> v.takeIf { it.isNotEmpty() }?.let { it.toLocale().displayName } ?: words.notSet
            is Control.App -> c.extra.firstOrNull { it.value == v }?.label ?: v.ifEmpty { words.notSet }
            is Control.PhoneList -> v.split(c.separator).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { words.notSet }
            is Control.Text, is Control.Bits, Control.Schedule, is Control.Structured, Control.ReadOnly -> v.ifEmpty { words.notSet }
        }
    }
}

private fun offered(only: Set<Int>?, not: Set<Int>, product: Int?) =
    product == null || (product !in not && (only == null || product in only))

sealed interface Control {
    @Serializable
    data object Toggle : Control

    /** [detail] is the Meta app's second line, such as "3K at 30fps" under "High resolution". */
    @Serializable
    data class Option(
        val value: String,
        val label: String,
        val hidden: Boolean = false,
        val detail: String? = null,
        val products: Set<Int>? = null,
        @SerialName("not_products") val notProducts: Set<Int> = emptySet(),
    ) {
        fun offeredOn(product: Int?) = offered(products, notProducts, product)
    }

    @Serializable
    data class Choice(val options: List<Option>) : Control {
        /** The options a row offers; the ones the Meta app keeps for other glasses show only in Advanced. */
        fun shown(current: String, product: Int?, engineering: Boolean = false) =
            options.filter { engineering || it.value == current || (!it.hidden && it.offeredOn(product)) }
    }

    @Serializable
    data class Range(val min: Double, val max: Double, val step: Double = 1.0, val unit: String = "") : Control {
        /** A unitless range as a share of its span. */
        fun percent(x: Double): String = "${((x - min) / (max - min) * 100).roundToInt()}%"


        /** A range with no unit reads as a share of its span. */
        val share: Boolean get() = unit.isEmpty() && min >= 0 && max > min
    }

    /** An open count or size: no bounds exist beyond the optional [min] and [max]. */
    @Serializable
    data class Number(
        val unit: String = "",
        @Serializable(SureLong::class) val min: Long? = null,
        @Serializable(SureLong::class) val max: Long? = null,
    ) : Control

    @Serializable
    data class Text(val max: Int = 100, val what: String = "") : Control

    /** A locale as the phone app writes it, en_GB. */
    @Serializable
    data object Locale : Control

    /** An installed app's package, for [role] "sms" or "media", plus fixed [extra] values. */
    @Serializable
    data class App(val role: String = "", val extra: List<Option> = emptyList()) : Control

    /** Phone numbers joined by [separator]. */
    @Serializable
    data class PhoneList(val separator: String = ",") : Control

    /** One number packing several values: [width] bits from [shift], named by [options] when wider than one bit. */
    @Serializable
    data class BitField(val label: String, val shift: Int, val width: Int = 1, val options: List<Option> = emptyList())

    @Serializable
    data class Bits(val fields: List<BitField>) : Control

    /** The continuous AI camera's JSON calendar: profiles of settings, and weekly windows that pick one. */
    @Serializable
    data object Schedule : Control

    /** An encoded value with a known layout; [schema] is the field map an editor is built from. */
    @Serializable
    data class Structured(val format: String, val schema: JsonObject = JsonObject(emptyMap())) : Control

    @Serializable
    data object ReadOnly : Control
}

/** A control by its "type" in the catalogue; one this version does not know is shown, not edited. */
private object ControlSerializer : JsonContentPolymorphicSerializer<Control>(Control::class) {
    override fun selectDeserializer(element: JsonElement) = when (element.jsonObject.getValue("type").jsonPrimitive.content) {
        "toggle" -> Control.Toggle.serializer()
        "choice" -> Control.Choice.serializer()
        "range" -> Control.Range.serializer()
        "number" -> Control.Number.serializer()
        "text" -> Control.Text.serializer()
        "locale" -> Control.Locale.serializer()
        "app" -> Control.App.serializer()
        "phone_list" -> Control.PhoneList.serializer()
        "bits" -> Control.Bits.serializer()
        "schedule" -> Control.Schedule.serializer()
        "structured" -> Control.Structured.serializer()
        else -> Control.ReadOnly.serializer()
    }
}

/** The display order of groups. */
val GROUPS = listOf(
    "Glasses", "Sound", "Touch and gestures", "Camera", "Video and live", "Meta AI", "Live AI and translation",
    "Calls and messages", "Notifications", "Music and media", "Connectivity", "Health and fitness",
    "Accessibility", "Privacy and data", "Updates and system", "Display", "Neural band gestures",
    "Developer and tests",
)

/** The phone's words for a switch's two states and for no value. */
data class DisplayWords(val on: String, val off: String, val notSet: String)

fun Double.numberText(): String = if (this == Math.floor(this) && Math.abs(this) < 1e15) this.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, this).trimEnd('0').trimEnd('.')

fun String.unitSuffix(): String = when (this) {
    "" -> ""
    "%" -> "%"
    "count" -> ""
    else -> " $this"
}

/** "en_GB" or "en-GB" as a Locale. */
fun String.toLocale(): java.util.Locale = java.util.Locale.forLanguageTag(this.trim().replace('_', '-'))

/** A Locale the way the phone app writes it: language, underscore, country. */
fun java.util.Locale.localeValue(): String = if (this.country.isEmpty()) this.language else "${this.language}_${this.country}"
