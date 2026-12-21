package com.macedonga.visor

import com.macedonga.visor.data.glasses.transport.L2capPlan
import com.macedonga.visor.data.glasses.transport.L2capTarget
import com.macedonga.visor.data.glasses.transport.PsmValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class L2capTargetsTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun secure(psm: Int) = L2capTarget(psm, secure = true)
    private fun insecure(psm: Int) = L2capTarget(psm, secure = false)

    @Test fun `the characteristic is the legacy then the secure psm, little-endian`() {
        PsmValues.parse(bytes(0x80, 0x00, 0x81, 0x00))!!.let { assertEquals(0x80, it.legacy); assertEquals(0x81, it.secure) }
        // No legacy PSM: Visor's old pick was the secure one, opened insecure.
        PsmValues.parse(bytes(0x00, 0x00, 0x81, 0x00))!!.let {
            assertNull(it.legacy); assertEquals(0x81, it.secure)
            assertEquals(listOf(secure(0x81), insecure(0x81)), it.targets)
        }
        // Two bytes: a legacy PSM alone.
        PsmValues.parse(bytes(0x80, 0x00))!!.let { assertEquals(0x80, it.legacy); assertNull(it.secure); assertEquals(listOf(insecure(0x80)), it.targets) }
        assertNull(PsmValues.parse(bytes(0, 0, 0, 0)))
        assertNull(PsmValues.parse(ByteArray(0)))
    }

    @Test fun `secure first, then the legacy psm, then the old pick`() {
        assertEquals(listOf(secure(0x81), insecure(0x80)), PsmValues.parse(bytes(0x80, 0x00, 0x81, 0x00))!!.targets)
        // A word out of the LE range is no PSM.
        assertEquals(listOf(insecure(0x80)), PsmValues.parse(bytes(0x80, 0x00, 0x00, 0x01))!!.targets)
    }

    @Test fun `what opened last goes first, and the default stays last`() {
        val plan = L2capPlan(0x80)
        assertEquals(listOf(insecure(0x80)), plan.targets(null, null))
        assertEquals(listOf(insecure(0x85), insecure(0x80)), plan.targets(insecure(0x85), null))
        val values = PsmValues.parse(bytes(0x80, 0x00, 0x81, 0x00))
        assertEquals(listOf(secure(0x81), insecure(0x80)), plan.targets(null, values))
        assertEquals(listOf(insecure(0x80), secure(0x81)), plan.targets(insecure(0x80), values))
    }
}
