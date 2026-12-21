package com.macedonga.visor

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.presentation.navigation.HomeKey
import com.macedonga.visor.presentation.navigation.MediaKey
import com.macedonga.visor.presentation.navigation.OnboardingKey
import com.macedonga.visor.presentation.navigation.RemindersKey
import com.macedonga.visor.presentation.navigation.navKey
import com.macedonga.visor.presentation.navigation.place
import com.macedonga.visor.presentation.navigation.startKeys
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a notification, the widget, the tile or a shortcut opens: the intent's place, and the screen it is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PlaceIntentTest {
    @Test fun `each place goes through an intent and back`() {
        val app: Application = ApplicationProvider.getApplicationContext()
        for (p in Destination.entries) assertEquals(p, MainActivity.intent(app, p).place())
        assertNull("no place, the home", MainActivity.intent(app).place())
        assertNull("one it does not know", Intent().putExtra("open", "nowhere").place())
        assertNull((null as Intent?).place())
        assertNull("from the recent apps: opened long ago", MainActivity.intent(app, Destination.LIVE).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).place())
    }

    @Test fun `the app opens on the launch place, over the setup the first time`() {
        assertEquals(listOf(HomeKey), (null as Destination?).startKeys(false))
        assertEquals(listOf(HomeKey, RemindersKey), Destination.REMINDERS.startKeys(false))
        assertEquals(listOf(HomeKey, OnboardingKey(welcome = true), MediaKey), Destination.GALLERY.startKeys(true))
        assertEquals("the update page is not a screen", listOf(HomeKey), Destination.UPDATE.startKeys(false))
    }

    @Test fun `every place but the update page is a screen`() {
        assertEquals(MediaKey, Destination.GALLERY.navKey())
        assertEquals(RemindersKey, Destination.REMINDERS.navKey())
        assertEquals(listOf(Destination.UPDATE), Destination.entries.filter { it.navKey() == null })
    }

    @Test fun `the launcher shortcuts name places Visor knows`() {
        val xml = File("src/main/res/xml/shortcuts.xml").readText()
        val named = Regex("""android:name="open"\s+android:value="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()
            .ifEmpty { Regex("""android:value="([^"]+)"\s+android:name="open"""").findAll(xml).map { it.groupValues[1] }.toList() }
        for (n in named) assertNotNull(n, Destination.of(n))
    }
}
