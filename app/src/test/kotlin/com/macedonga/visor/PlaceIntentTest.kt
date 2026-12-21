package com.macedonga.visor

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.setup.Place
import com.macedonga.visor.presentation.navigation.HomeKey
import com.macedonga.visor.presentation.navigation.MediaKey
import com.macedonga.visor.presentation.navigation.OnboardingKey
import com.macedonga.visor.presentation.navigation.RemindersKey
import com.macedonga.visor.presentation.navigation.keyOf
import com.macedonga.visor.presentation.navigation.placeOf
import com.macedonga.visor.presentation.navigation.startOf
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
        for (p in Place.entries) assertEquals(p, placeOf(MainActivity.intent(app, p)))
        assertNull("no place, the home", placeOf(MainActivity.intent(app)))
        assertNull("one it does not know", placeOf(Intent().putExtra("open", "nowhere")))
        assertNull(placeOf(null))
        assertNull("from the recent apps: opened long ago", placeOf(MainActivity.intent(app, Place.LIVE).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
    }

    @Test fun `the app opens on the launch place, over the setup the first time`() {
        assertEquals(listOf(HomeKey), startOf(false, null))
        assertEquals(listOf(HomeKey, RemindersKey), startOf(false, Place.REMINDERS))
        assertEquals(listOf(HomeKey, OnboardingKey(welcome = true), MediaKey), startOf(true, Place.GALLERY))
        assertEquals("the update page is not a screen", listOf(HomeKey), startOf(false, Place.UPDATE))
    }

    @Test fun `every place but the update page is a screen`() {
        assertEquals(MediaKey, keyOf(Place.GALLERY))
        assertEquals(RemindersKey, keyOf(Place.REMINDERS))
        assertEquals(listOf(Place.UPDATE), Place.entries.filter { keyOf(it) == null })
    }

    @Test fun `the launcher shortcuts name places Visor knows`() {
        val xml = File("src/main/res/xml/shortcuts.xml").readText()
        val named = Regex("""android:name="open"\s+android:value="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()
            .ifEmpty { Regex("""android:value="([^"]+)"\s+android:name="open"""").findAll(xml).map { it.groupValues[1] }.toList() }
        for (n in named) assertNotNull(n, Place.of(n))
    }
}
