package com.macedonga.visor

import com.macedonga.visor.data.identity.MetaUserAgent
import org.junit.Assert.assertEquals
import org.junit.Test

class MetaUserAgentTest {
    private fun phone(soc: String?, abis: List<String>) = MetaUserAgent.Phone(
        httpAgent = "Dalvik/2.1.0 (Linux; U; Android 16; Pixel 9 Build/BP2A)",
        locale = "es_ES",
        carrier = "Vodafone ES",
        manufacturer = "Google",
        brand = "google",
        model = "Pixel 9",
        release = "16",
        abis = abis,
        density = 2.625f,
        width = 1080,
        height = 2424,
        soc = soc,
    )

    @Test fun `the agent is the Meta app's, its values escaped as a form's`() {
        assertEquals(
            "Dalvik/2.1.0 (Linux; U; Android 16; Pixel 9 Build/BP2A) [FBAN/StellaForAndroid;FBAV/303.0.0.32.161;" +
                "FBPN/com.facebook.stella;FBLC/es_ES;FBBV/1136988404;FBCR/Vodafone+ES;FBMF/Google;FBBD/google;" +
                "FBDV/Pixel+9;FBSV/16;FBCA/armeabi-v7a:armeabi;FBDM/{density=2.625,width=1080,height=2424};" +
                "FBSN/Android;FBSOC/Tensor+G4;]",
            MetaUserAgent.format(phone("Tensor G4", listOf("armeabi-v7a", "armeabi"))),
        )
    }

    @Test fun `an older phone names no chip, and a single ABI leaves the second empty`() {
        val agent = MetaUserAgent.format(phone(null, listOf("arm64-v8a")))
        assertEquals(true, agent.endsWith("FBCA/arm64-v8a:;FBDM/{density=2.625,width=1080,height=2424};FBSN/Android;]"))
    }
}
