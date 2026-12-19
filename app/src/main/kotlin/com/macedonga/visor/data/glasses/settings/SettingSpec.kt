package com.macedonga.visor.data.glasses.settings

import com.macedonga.visor.domain.model.settings.Control
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.number
import com.macedonga.visor.domain.util.objects
import org.json.JSONArray
import org.json.JSONObject

internal fun loadSpecs(): Map<String, SettingSpec> {
    val stream = GlassesSettings::class.java.getResourceAsStream("settings_ui.json") ?: return emptyMap()
    val array = JSONArray(stream.bufferedReader().use { it.readText() })
    return array.objects().map(::parseSpec).associateBy { it.key }
}

// The Meta app's own translation where the catalogue has one ("label_it"), else the English.
private val language = java.util.Locale.getDefault().language

private fun JSONObject.text(name: String): String? =
    optString("${name}_$language").ifEmpty { null } ?: optString(name).ifEmpty { null }

private fun JSONObject.ids(name: String): Set<Int>? = optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }

private fun parseOption(o: JSONObject) = Control.Option(
    o.getString("value"), o.text("label")!!, o.optBoolean("hidden"), o.text("detail"), o.ids("products"), o.ids("not_products").orEmpty(),
)

private fun parseSpec(o: JSONObject): SettingSpec = SettingSpec(
    key = o.getString("key"),
    label = o.text("label")!!,
    note = o.text("note"),
    group = o.getString("group"),
    control = parseControl(o.getJSONObject("control")),
    invert = o.optBoolean("invert"),
    confidence = o.optString("confidence", "low"),
    products = o.ids("products"),
    notProducts = o.ids("not_products").orEmpty(),
)

private fun parseControl(c: JSONObject): Control = when (c.getString("type")) {
    "toggle" -> Control.Toggle
    "choice" -> Control.Choice(c.getJSONArray("options").objects().map(::parseOption))
    "range" -> Control.Range(c.getDouble("min"), c.getDouble("max"), c.optDouble("step", 1.0), c.optString("unit"))
    "number" -> Control.Number(
        unit = c.optString("unit"),
        min = if (c.has("min")) c.getLong("min") else null,
        max = if (c.has("max")) c.getLong("max") else null,
    )
    "text" -> Control.Text(c.optInt("max", 100), c.optString("what"))
    "locale" -> Control.Locale
    "app" -> Control.App(
        role = c.optString("role"),
        extra = c.optJSONArray("extra")?.objects()?.map(::parseOption).orEmpty(),
    )
    "phone_list" -> Control.PhoneList(c.optString("separator", ","))
    "bits" -> c.getJSONArray("fields").let { a ->
        Control.Bits(
            a.objects().map { f ->
                Control.BitField(
                    label = f.text("label")!!,
                    shift = f.getInt("shift"),
                    width = f.optInt("width", 1),
                    options = f.optJSONArray("options")?.objects()?.map(::parseOption).orEmpty(),
                )
            },
        )
    }
    "schedule" -> Control.Schedule
    "structured" -> Control.Structured(c.getString("format"), c.optJSONObject("schema") ?: JSONObject())
    else -> Control.ReadOnly
}
