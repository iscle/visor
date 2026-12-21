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
            failed(LiveProblem.WIFI_OFF).retries(direct,
                wifiOn = true,
                lanReachable = false
            )
        )
        assertFalse(
            "still off",
            failed(LiveProblem.WIFI_OFF).retries(direct, wifiOn = false, lanReachable = true)
        )
        assertTrue(
            "on the home network, Ethernet counts",
            failed(LiveProblem.WIFI_OFF).retries(network, wifiOn = false, lanReachable = true)
        )
    }

    @Test
    fun `a network picked`() {
        assertTrue(failed(LiveProblem.NO_NETWORK).retries(direct, false, false))
        assertFalse("none yet", failed(LiveProblem.NO_NETWORK).retries(network, true, true))
        assertTrue(
            failed(LiveProblem.NO_NETWORK).retries(network.copy(wifiSsid = "Home", wifiPassword = "pw"),
                true,
                true
            )
        )
        assertTrue(
            failed(LiveProblem.NO_NETWORK).retries(network.copy(wifiSsid = "Cafe", wifiOpen = true),
                true,
                true
            )
        )
    }

    @Test
    fun `nothing else starts it again`() {
        assertFalse(LiveStatus().retries(direct, true, true))
        assertFalse(LiveStatus(LivePhase.RUNNING).retries(direct, true, true))
        assertFalse(failed(LiveProblem.GAVE_UP).retries(direct, true, true))
    }
}
