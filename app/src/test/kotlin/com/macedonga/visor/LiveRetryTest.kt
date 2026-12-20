package com.macedonga.visor

import com.macedonga.visor.domain.model.media.LivePhase
import com.macedonga.visor.domain.model.media.LiveProblem
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.LiveStatus
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.presentation.live.retries
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Back on Live's screen, a Live that failed for want of Wi-Fi or a network starts again once that is put right. */
class LiveRetryTest {
    private val direct = LiveSettings()
    private val network = LiveSettings(wifi = LiveWifi.NETWORK)
    private fun failed(p: LiveProblem) = LiveStatus(LivePhase.FAILED, p)

    @Test
    fun `Wi-Fi turned on`() {
        assertTrue(
            retries(
                failed(LiveProblem.WIFI_OFF),
                direct,
                wifiOn = true,
                lanReachable = false
            )
        )
        assertFalse(
            "still off",
            retries(failed(LiveProblem.WIFI_OFF), direct, wifiOn = false, lanReachable = true)
        )
        assertTrue(
            "on the home network, Ethernet counts",
            retries(failed(LiveProblem.WIFI_OFF), network, wifiOn = false, lanReachable = true)
        )
    }

    @Test
    fun `a network picked`() {
        assertTrue(retries(failed(LiveProblem.NO_NETWORK), direct, false, false))
        assertFalse("none yet", retries(failed(LiveProblem.NO_NETWORK), network, true, true))
        assertTrue(
            retries(
                failed(LiveProblem.NO_NETWORK),
                network.copy(wifiSsid = "Home", wifiPassword = "pw"),
                true,
                true
            )
        )
        assertTrue(
            retries(
                failed(LiveProblem.NO_NETWORK),
                network.copy(wifiSsid = "Cafe", wifiOpen = true),
                true,
                true
            )
        )
    }

    @Test
    fun `nothing else starts it again`() {
        assertFalse(retries(LiveStatus(), direct, true, true))
        assertFalse(retries(LiveStatus(LivePhase.RUNNING), direct, true, true))
        assertFalse(retries(failed(LiveProblem.GAVE_UP), direct, true, true))
    }
}
