package com.macedonga.visor

import com.macedonga.visor.domain.login.bloks.decodeBloksJson
import com.macedonga.visor.domain.login.bloks.toBloksJson
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.presentation.kit.known
import com.macedonga.visor.presentation.kit.nameRes
import com.macedonga.visor.presentation.kit.textRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The consent sheet and the apps screen name every scope Visor grants; Bloks JSON keeps its order and its 1/0. */
class KitScopesTest {
    @Test fun `every scope Visor grants has a name and words`() {
        assertEquals(14, Scope.known.size)
        assertEquals(Scope.known.size, Scope.known.toSet().size)
        for (scope in Scope.known) {
            assertNotNull(scope.id, scope.nameRes)
            scope.textRes
        }
        assertNull(Scope("nobody.knows").nameRes)
    }

    @Test fun `bloks json writes as JsonWriter does and reads back`() {
        val value = linkedMapOf("b" to true, "a" to listOf(1, 2.5, null, "x\u2028\"y\""))
        assertEquals("""{"b":1,"a":[1,2.5,null,"x\u2028\"y\""]}""", value.toBloksJson(boolsAsInts = true))
        assertEquals("""{"b":true,"a":[1,2.5,null,"x\u2028\"y\""]}""", value.toBloksJson(boolsAsInts = false))
        assertEquals("", null.toBloksJson(boolsAsInts = false))
        assertEquals(mapOf("b" to true, "a" to listOf(1, 2.5, null, "x\u2028\"y\"")), value.toBloksJson(boolsAsInts = false).decodeBloksJson())
    }
}
