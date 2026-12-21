package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.domain.model.settings.McType
import com.macedonga.visor.domain.model.settings.McValue
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The mctables and the values file for each kind of value, a value of the wrong type and params of unknown type
 * among them. The digests and the JSON are what the app wrote when the values were still untyped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McTablesTest {
    @Before fun keys() {
        FakeKeystore.install()
        FakeHttp.start { throw IOException("no network in tests: $it") }
        File(context.filesDir, "mobileconfig/none").mkdirs()
    }

    private val names = listOf(
        "7:cfg/one:0:on:1:count:2:ratio:3:text:4:none:5:odd:6:zero:7:asInt:8:sint:9:sbool:10:mism:11:mism2:12:mism3",
        "8:smartglasses_test_config:0:test_1", "9:smartglasses_test_config_sessioned:0:gw_test_1",
    )

    // {config, param, type, slot}, and 0 for a sessioned one. odd is of type 5 and zero of type 0, which no build knows.
    private val params = listOf(
        longArrayOf(7, 0, 1, 0), longArrayOf(7, 1, 2, 0), longArrayOf(7, 2, 4, 0), longArrayOf(7, 3, 3, 0), longArrayOf(7, 4, 1, 1),
        longArrayOf(7, 5, 5, 1), longArrayOf(7, 6, 0, 2), longArrayOf(7, 7, 4, 1), longArrayOf(7, 8, 2, 1, 0), longArrayOf(7, 9, 1, 0, 0),
        longArrayOf(7, 10, 1, 2), longArrayOf(7, 11, 2, 2), longArrayOf(7, 12, 3, 1), longArrayOf(8, 0, 1, 3), longArrayOf(9, 0, 1, 3, 0),
    )

    private val values = """[{"cfg/one.on":true,"value_source":0},{"cfg/one.count":5,"value_source":0},{"cfg/one.ratio":1.0,"value_source":0},""" +
        """{"cfg/one.text":"é \"q\"","value_source":0},{"list":[1],"value_source":0},{"cfg/one.odd":3,"value_source":0}]"""

    // A whole number to a double param; text, a double and a whole number each to a param of another type; unknown types.
    private val changes = mapOf(
        "cfg/one.asInt" to McValue.Int64(7), "cfg/one.mism" to McValue.Text("true"), "cfg/one.mism2" to McValue.Real(1.5),
        "cfg/one.mism3" to McValue.Int64(3), "cfg/one.sint" to McValue.Int64(-9), "cfg/one.sbool" to McValue.Bool(true),
        "cfg/one.odd" to McValue.Bool(true), "cfg/one.zero" to McValue.Int64(1), "cfg/one.none" to McValue.Bool(false),
        "cfg/one.ratio" to McValue.Real(2.5),
    )

    private fun tables(zip: ByteArray): Map<String, String> = ZipInputStream(zip.inputStream()).use { z ->
        generateSequence { z.nextEntry }.associate { e ->
            e.name to MessageDigest.getInstance("SHA-256").digest(z.readBytes()).joinToString("") { "%02x".format(it) }
        }
    }

    @Test fun `each type of value makes the same tables and the same values file`() {
        val c = reach().glassesConfig()
        reach().mediaImport().bugReportReader!!(MobileConfig.report(values, names, params))
        val s = c.state.value
        assertEquals(McType.UNKNOWN, s.params.getValue("cfg/one.odd").type)
        assertEquals(McType.UNKNOWN, s.params.getValue("cfg/one.zero").type)
        assertEquals(
            listOf(McValue.Bool(true), McValue.Int64(5), McValue.Real(1.0), McValue.Text("é \"q\""), McValue.Raw(JsonArray(listOf(JsonPrimitive(1)))), McValue.Int64(3)),
            listOf("cfg/one.on", "cfg/one.count", "cfg/one.ratio", "cfg/one.text", "list", "cfg/one.odd").map { s.values[it] },
        )
        val empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        assertEquals(
            mapOf(
                "sessionless.data/" to empty, "params.data/" to empty,
                "sessionless.data/0.mctable" to "e4d4d2f2e38a24b0989dfbc6b6e868f174ecb6d1016b772953acc4ebfac5a262",
                "params.data/0.mctable" to "637f0b360eb287d6c003621be9c7991fbc30e7b0bd85d866e65ba3103c846f3b",
            ),
            tables(c.preview(changes).second),
        )
        // Nothing sessioned: the sessioned table gets its filler.
        assertEquals(
            mapOf(
                "sessionless.data/" to empty, "params.data/" to empty,
                "sessionless.data/0.mctable" to "c68fe9c9b17a9838102d80a36713e188e5e2c332bc74e89949ef01e18a0c9bd0",
                "params.data/0.mctable" to "089c6b7f9c9514e0fec483668817d554c95c5c812a404d467c27e535187398e4",
            ),
            tables(c.preview(emptyMap()).second),
        )
        assertEquals(
            """[{"cfg/one.count":5,"value_source":0},{"cfg/one.ratio":2.5,"value_source":0},{"cfg/one.text":"é \"q\"","value_source":0},""" +
                """{"list":[1],"value_source":0},{"cfg/one.on":true,"value_source":0},{"cfg/one.odd":true,"value_source":0},""" +
                """{"cfg/one.asInt":7,"value_source":0},{"cfg/one.mism":"true","value_source":0},{"cfg/one.mism2":1.5,"value_source":0},""" +
                """{"cfg/one.mism3":3,"value_source":0},{"cfg/one.sint":-9,"value_source":0},{"cfg/one.sbool":true,"value_source":0},""" +
                """{"cfg/one.zero":1,"value_source":0},{"cfg/one.none":false,"value_source":0}]""",
            Private.call(c, "valuesJson", s.values + changes) as String,
        )
    }
}
