package com.macedonga.visor

import com.macedonga.visor.domain.model.settings.Gate
import com.macedonga.visor.domain.model.settings.McType
import com.macedonga.visor.domain.model.settings.McValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typed MobileConfig values: what they read as and what they show. */
class McValueTest {
    @Test fun `type codes, and unknown ones`() {
        assertEquals(listOf(McType.UNKNOWN, McType.BOOL, McType.INT64, McType.STRING, McType.DOUBLE, McType.UNKNOWN, McType.UNKNOWN, McType.UNKNOWN), (0..7).map(McType::of))
        assertEquals(McType.UNKNOWN, McType.of(-1))
    }

    @Test fun `a value shows and counts as it did untyped`() {
        val raw = McValue.Raw(JsonArray(listOf(JsonPrimitive(1))))
        assertEquals(listOf("true", "60", "1.5", "1.0E10", "a b", "[1]"), listOf(McValue.Bool(true), McValue.Int64(60), McValue.Real(1.5), McValue.Real(1e10), McValue.Text("a b"), raw).map { it.text })
        assertEquals(listOf(60L, 1L, null, null, null), listOf(McValue.Int64(60), McValue.Real(1.9), McValue.Text("60"), McValue.Bool(true), raw).map { it.long })
        assertTrue(McValue.Real(0.0).matches(McValue.Int64(0)))
        assertFalse(McValue.Text("1.0").matches(McValue.Int64(1)))
        assertFalse(McValue.Int64(1).matches(McValue.Bool(true)))
        assertTrue(raw.matches(McValue.Text("[1]")))
    }

    @Test fun `a floor holds at any build but -1, whatever the type`() {
        val floor = Gate.Config("x", McValue.Text("0"), floor = true)
        assertEquals(listOf(true, true, false, false, false, false), listOf(McValue.Int64(5), McValue.Text(" 7 "), McValue.Int64(-1), McValue.Text("-1"), McValue.Bool(true), null).map(floor::holds))
        assertNull(McValue.Text("x").long)
    }
}
