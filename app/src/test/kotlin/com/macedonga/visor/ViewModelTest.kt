package com.macedonga.visor

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.macedonga.visor.presentation.home.HomeViewModel
import com.macedonga.visor.presentation.settings.SettingsViewModel
import com.macedonga.visor.presentation.onboarding.OnboardingViewModel
import com.macedonga.visor.presentation.onboarding.Page
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ViewModelTest {
    @Test fun `setup walks back to where it came from`() {
        ActivityScenario.launch(TestHost::class.java).onActivity { a ->
            val m = ViewModelProvider(a)[OnboardingViewModel::class.java]
            m.begin(welcome = true, changeOwner = false)
            assertEquals(Page.WELCOME, m.page)
            m.next(); assertEquals(Page.ACCESS, m.page)
            assertTrue(m.back()); assertEquals(Page.WELCOME, m.page); assertFalse(m.back())
            m.begin(welcome = false, changeOwner = true); assertEquals(Page.LOGIN, m.page)
        }
    }

    @Test fun `home without a pair`() {
        ActivityScenario.launch(TestHost::class.java).onActivity { a ->
            val s = ViewModelProvider(a)[HomeViewModel::class.java].state.value
            assertEquals(null, s.currentPair); assertTrue(s.shots.isEmpty())
            ViewModelProvider(a)[SettingsViewModel::class.java]
        }
    }
}
