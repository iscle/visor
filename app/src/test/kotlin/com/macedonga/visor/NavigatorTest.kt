package com.macedonga.visor

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.presentation.navigation.HomeKey
import com.macedonga.visor.presentation.navigation.LiveKey
import com.macedonga.visor.presentation.navigation.LoginKey
import com.macedonga.visor.presentation.navigation.MediaKey
import com.macedonga.visor.presentation.navigation.Navigator
import com.macedonga.visor.presentation.navigation.OnboardingKey
import com.macedonga.visor.presentation.navigation.SettingsKey
import org.junit.Assert.*
import org.junit.Test

class NavigatorTest {
    private fun at(vararg keys: NavKey) = Navigator(NavBackStack(*keys))

    @Test fun `back keeps the last screen`() {
        val nav = at(HomeKey, SettingsKey)
        repeat(3) { nav.back() }
        assertEquals(listOf<NavKey>(HomeKey), nav.backStack.toList())
    }

    @Test fun `a place from outside opens once while it is in front`() {
        val nav = at(HomeKey)
        repeat(2) { nav.show(MediaKey) }
        nav.open(SettingsKey); nav.show(MediaKey)
        assertEquals(listOf(HomeKey, MediaKey, SettingsKey, MediaKey), nav.backStack.toList())
    }

    @Test fun `only Live sends the home to the top`() {
        val nav = at(HomeKey)
        nav.open(MediaKey); assertFalse(nav.homeReturn.toTop)
        nav.open(LiveKey); assertTrue(nav.homeReturn.toTop)
    }

    @Test fun `setup ends on the home`() {
        val setup = OnboardingKey(welcome = true)
        at(HomeKey, setup, LoginKey).let { it.home(); assertEquals(listOf<NavKey>(HomeKey), it.backStack.toList()) }
        at(setup).let { it.leave(setup); assertEquals(listOf<NavKey>(HomeKey), it.backStack.toList()) }
        at(HomeKey, setup, LoginKey).let { it.leave(setup); assertEquals(LoginKey, it.current) }
    }

    @Test fun `places keep the names shortcuts and notifications use`() {
        assertEquals(listOf("gallery", "live", "metaai", "accounts", "reminders", "update"), Destination.entries.map { it.extra })
        assertNull(Destination.of("elsewhere")); assertNull(Destination.of(null))
    }
}
