package com.macedonga.visor

import com.macedonga.visor.data.glasses.connection.BAND_2GHZ
import com.macedonga.visor.data.glasses.connection.BAND_5GHZ
import com.macedonga.visor.data.glasses.connection.BAND_AUTO
import com.macedonga.visor.data.glasses.connection.PhoneGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's Wi-Fi Direct group: its name, and where a try goes after one failed. */
class WifiGroupTest {
    @Test fun `a group is named and locked as the Meta app's`() {
        val names = List(20) { PhoneGroup.randomName() }
        assertTrue(names.all { Regex("DIRECT-FB-[a-z]{4}").matches(it) })
        assertTrue("random", names.toSet().size > 1)
        val passwords = List(20) { PhoneGroup.randomPassword() }
        assertTrue(passwords.all { Regex("[a-z]{63}").matches(it) })
        assertTrue("random", passwords.toSet().size > 1)
    }

    @Test fun `a try goes where it was asked, unless one failed there`() {
        assertEquals(2462, PhoneGroup.frequency(BAND_2GHZ, 2462, emptySet()))
        assertEquals("nothing failed: Android's choice", 0, PhoneGroup.frequency(BAND_2GHZ, 0, emptySet()))
        assertEquals(2437, PhoneGroup.frequency(BAND_2GHZ, 2462, setOf(2462)))
        assertEquals(2412, PhoneGroup.frequency(BAND_2GHZ, 0, setOf(2462, 2437)))
        assertEquals("every channel failed", 0, PhoneGroup.frequency(BAND_2GHZ, 0, setOf(2412, 2437, 2462)))
        assertEquals(5180, PhoneGroup.frequency(BAND_5GHZ, 5745, setOf(5745)))
        val any = PhoneGroup.frequency(BAND_AUTO, 2437, setOf(2437))
        assertNotEquals(2437, any)
        assertTrue(any > 0)
    }
}
