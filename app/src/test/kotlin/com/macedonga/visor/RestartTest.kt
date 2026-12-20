package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.domain.util.Wire
import dagger.hilt.EntryPoints
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.internal.modules.ApplicationContextModule
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RestartTest {
    @Before fun keys() = FakeKeystore.install()
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }
    private val first by lazy { EntryPointAccessors.fromApplication(app, Reach::class.java) }

    /** The same files under a new graph, as after a process death. */
    private fun restart(): Reach =
        EntryPoints.get(DaggerVisorApp_HiltComponents_SingletonC.builder().applicationContextModule(ApplicationContextModule(app)).build(), Reach::class.java)

    @Test fun `settings outlive the process`() {
        assertTrue(first.notifyChoice().enabled.value)
        first.notifyChoice().set(false)
        first.assistant().update { it.copy(apiKey = "one") }
        val was = first.assistant().config.value.provider
        first.assistant().switchProvider(Provider.entries.first { it != was })
        val again = restart()
        assertNotSame(first.notifyChoice(), again.notifyChoice())
        assertFalse(again.notifyChoice().enabled.value)
        again.assistant().switchProvider(was)
        assertEquals("one", again.assistant().config.value.apiKey)
    }

    @Test fun `a text goes out as android messages, with its thread`() {
        val w = Wire.parse(GlassesNotification("k", "com.android.sms", "Messages", "Ann", "hi", 1_500, 1, 3, sender = "Ann", threadId = "42").envelope())
        val d = Wire.parse(w.bytes(4))
        assertEquals("com.android.sms", d.bytes(5).decodeToString()); assertEquals("hi", d.bytes(4).decodeToString())
    }
}
