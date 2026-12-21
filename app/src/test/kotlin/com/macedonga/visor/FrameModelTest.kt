package com.macedonga.visor

import com.macedonga.visor.domain.model.glasses.FrameStyle
import com.macedonga.visor.domain.model.glasses.productName
import com.macedonga.visor.presentation.stage.FrameModel
import com.macedonga.visor.presentation.stage.variants
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FrameModelTest {

    /** A model's glTF JSON, from the first chunk of its glb. */
    private class Gltf(asset: String) {
        val json: JsonObject

        init {
            val bytes = File("src/main/assets/$asset").readBytes()
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("glTF", String(bytes, 0, 4))
            json = Json.parseToJsonElement(String(bytes, 20, header.getInt(12))).jsonObject
        }

        fun list(key: String): List<JsonObject> = (json[key] as? JsonArray)?.map { it.jsonObject }.orEmpty()
        fun name(o: JsonObject): String? = o["name"]?.jsonPrimitive?.content
        val nodes get() = list("nodes")
        fun node(name: String): Int = nodes.indexOfFirst { name(it) == name }
        fun parent(i: Int): Int? = nodes.indexOfFirst { n -> n["children"]?.jsonArray?.any { it.jsonPrimitive.int == i } == true }.takeIf { it >= 0 }
        fun ancestors(i: Int): List<Int> = generateSequence(parent(i)) { parent(it) }.toList()
        val variants: List<String>
            get() = json["extensions"]?.jsonObject?.get("KHR_materials_variants")?.jsonObject?.get("variants")?.jsonArray
                ?.map { it.jsonObject["name"]!!.jsonPrimitive.content }.orEmpty()

        /** The node an animation turns. */
        fun turned(animation: String): Int = list("animations").first { name(it) == animation }["channels"]!!.jsonArray
            .first().jsonObject["target"]!!.jsonObject["node"]!!.jsonPrimitive.int
    }

    @Test
    fun `a Gen 3 pair is drawn with its own model, any other with the first one`() {
        assertEquals(FrameModel.WAYFARER_GEN3, FrameModel.forProduct(262))
        assertEquals(FrameModel.WAYFARER, FrameModel.forProduct(266))
        assertEquals(FrameModel.WAYFARER, FrameModel.forProduct(null))
        assertEquals("Ray-Ban Meta (Gen 3)", 262.productName())
    }

    @Test
    fun `every model has the parts the stage and the screens look for`() {
        for (model in FrameModel.entries) {
            val gltf = Gltf(model.asset)
            for (part in listOf("front", "led", "inner_led", "button", "temple_l", "temple_r")) {
                assertTrue("${model.asset} has no $part", gltf.node(part) >= 0)
            }
            val materials = gltf.list("materials").mapNotNull(gltf::name)
            assertTrue(model.asset, materials.containsAll(listOf("led", "inner_led", "button")))
            assertTrue("${model.asset} has no lens the stage polishes", materials.any { it.startsWith("lens") })
        }
    }

    @Test
    fun `every model folds both temples, the capture button with the right one`() {
        for (model in FrameModel.entries) {
            val gltf = Gltf(model.asset)
            val left = gltf.turned("fold_l")
            val right = gltf.turned("fold_r")
            assertTrue(model.asset, left != right)
            assertTrue("${model.asset}: the button stays put as the right temple folds", right in gltf.ancestors(gltf.node("button")))
        }
    }

    private fun look(color: String, lens: String) = FrameStyle("wayfarer", null, color, null, lens, null, null)

    @Test
    fun `every model has a finish and tint for any look`() {
        val looks = listOf(
            look("shiny_black", "transitions_grey"),
            look("matte_black", "clear"),
            look("shiny_havana", "g15_green"),
            look("shiny_black", "polarized_sapphire_blue"),
            null,
        )
        for (model in FrameModel.entries) {
            val names = Gltf(model.asset).variants
            for (look in looks) assertTrue("${model.asset} draws none of ${look.variants()}", look.variants().any { it in names })
        }
    }
}
