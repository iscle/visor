package com.macedonga.visor.data.pairs

import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.identity.nonBlank
import com.macedonga.visor.data.identity.obj
import com.macedonga.visor.data.identity.path
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.domain.model.glasses.FrameStyle
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private const val SKU_BY_SERIAL_DOC = "4202737896304772420844801417"
private const val ASSETS_BY_SERIAL_DOC = "25668666958136502534293903381"
// Asset category 2 is the device image the Meta app shows for each pair.
private const val DEVICE_IMAGE = 2

/** What Meta knows of a pair, by its serial: how it looks, and its picture. */
@Singleton
class MetaPairs @Inject constructor(private val graph: MetaGraph) {
    /**
     * WearableDeviceSKUBySerialNumber, the Meta app's own query: the look of the glasses with [serial]. Null when Meta
     * has no record of them. [token] is the AR token from the login.
     */
    suspend fun look(token: Token, serial: String, locale: String = "en_US"): FrameStyle? {
        val (_, json) = graph.query(token, "WearableDeviceSKUBySerialNumber", SKU_BY_SERIAL_DOC, buildJsonObject { put("serial_number", serial) }, locale)
        val edges = json.path("data", "xar_ar_ent_wearable_device_sku_query_by_serial_number")?.get("edges") as? JsonArray ?: return null
        val node = (edges.firstOrNull() as? JsonObject)?.obj("node") ?: return null
        val style = node.obj("frame_style_new")
        val color = node.obj("frame_color_new")
        val lens = node.obj("lens_color_new")
        return FrameStyle(
            style = style?.nonBlank("frame_style"),
            styleName = style?.nonBlank("frame_style_display_name"),
            color = color?.nonBlank("frame_color"),
            colorName = color?.nonBlank("frame_color_display_name"),
            lens = lens?.nonBlank("lens_color"),
            lensName = lens?.nonBlank("lens_color_display_name"),
            size = node.nonBlank("device_size"),
        )
    }

    /**
     * WearableDeviceAssetsBySerialNumbers, the Meta app's own query: each pair's picture by serial. The picture for the
     * pair's SKU comes first; the one for its device type, a stock frame, only when there is none.
     */
    suspend fun pictures(token: Token, serials: List<String>): Map<String, PairPicture> {
        val variables = buildJsonObject {
            put("include_status", true)
            putJsonArray("serial_numbers") { serials.forEach { add(JsonPrimitive(it)) } }
        }
        val (_, json) = graph.query(token, "WearableDeviceAssetsBySerialNumbers", ASSETS_BY_SERIAL_DOC, variables, locale = null)
        val categories = json.path("data", "xar_wearable_device_assets_by_serial_numbers")?.get("data") as? JsonArray
            ?: return emptyMap()
        val images = categories.mapNotNull { it as? JsonObject }.firstOrNull { (it["asset_category"] as? JsonPrimitive)?.intOrNull == DEVICE_IMAGE }
            ?: return emptyMap()
        return (images["serial_specific"] as? JsonArray).orEmpty().mapNotNull { entry ->
            val o = entry as? JsonObject ?: return@mapNotNull null
            val serial = o.nonBlank("serial_number") ?: return@mapNotNull null
            val picture = o.image("sku_specific") ?: o.image("device_specific") ?: return@mapNotNull null
            serial to picture
        }.toMap()
    }
}

private fun JsonObject.image(group: String): PairPicture? =
    (obj(group)?.get("assets") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstNotNullOfOrNull { a ->
        a.nonBlank("asset_manager_url")?.takeIf { a.nonBlank("asset_type") == "IMAGE" && a.nonBlank("status") == "ACTIVE" }
            ?.let { PairPicture(it, a.nonBlank("asset_manager_url_dark")) }
    }
