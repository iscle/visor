package com.macedonga.visor

import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.entry.DeveloperActivity
import com.macedonga.visor.entry.DeveloperReceiver
import com.macedonga.visor.entry.EntryComponents
import com.macedonga.visor.entry.FrameService
import com.macedonga.visor.entry.MirrorListener
import com.macedonga.visor.entry.ToolkitActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What data asks of the entry layer names the components the manifest declares. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EntryComponentsTest {
    @Before fun keys() = FakeKeystore.install()
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }
    private val components by lazy { EntryComponents(app) }

    @Test fun `the listener and developer mode's own components`() {
        assertEquals(ComponentName(app, MirrorListener::class.java), components.mirrorListener)
        assertEquals(
            listOf(DeveloperActivity::class.java, DeveloperReceiver::class.java, FrameService::class.java).map { ComponentName(app, it) },
            components.developerOnly,
        )
    }

    @Test fun `the screens open where they should`() {
        val developer = components.developerIntent("com.macedonga.visor.action.TAKE_PHOTO")
        assertEquals("com.macedonga.visor.action.TAKE_PHOTO", developer.action)
        assertEquals(ComponentName(app, DeveloperActivity::class.java), developer.component)
        val toolkit = components.toolkitScreen()
        assertEquals(ComponentName(app, ToolkitActivity::class.java), toolkit.component)
        assertNotEquals(0, toolkit.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        val gallery = components.screen(Destination.GALLERY)
        assertEquals(ComponentName(app, MainActivity::class.java), gallery.component)
        assertEquals(MainActivity.intent(app, Destination.GALLERY).extras?.keySet(), gallery.extras?.keySet())
    }
}
