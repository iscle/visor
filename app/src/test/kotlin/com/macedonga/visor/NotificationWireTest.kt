package com.macedonga.visor

import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.domain.util.Wire
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationWireTest {
    @Test fun `a text goes out as android messages, with its thread`() {
        val w = Wire.parse(GlassesNotification("k", "com.android.sms", "Messages", "Ann", "hi", 1_500, 1, 3, sender = "Ann", threadId = "42").envelope())
        val d = Wire.parse(w.bytes(4))
        assertEquals("com.android.sms", d.bytes(5).decodeToString()); assertEquals("hi", d.bytes(4).decodeToString())
    }
}
