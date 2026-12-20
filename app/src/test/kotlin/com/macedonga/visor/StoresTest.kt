package com.macedonga.visor

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.notifications.NotifyChoice
import com.macedonga.visor.domain.model.assistant.Provider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class StoresTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `notifications are on until switched off, and stay off`() {
        assertTrue(NotifyChoice(context).enabled.value)
        NotifyChoice(context).set(false)
        assertFalse(NotifyChoice(context).enabled.value)
    }

    @Test fun `each provider keeps its own key`() {
        val s = AssistantConfigStore(context)
        val first = s.config.value.provider
        s.update { it.copy(apiKey = "one") }
        val other = Provider.entries.first { it != first }
        s.switchProvider(other); s.update { it.copy(apiKey = "two") }
        s.switchProvider(first)
        assertEquals("one", AssistantConfigStore(context).config.value.apiKey)
    }
}
