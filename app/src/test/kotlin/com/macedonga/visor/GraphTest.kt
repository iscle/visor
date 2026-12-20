package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GraphTest {
    @Test fun `the app starts with its whole graph, and its components exist`() {
        val app = ApplicationProvider.getApplicationContext<VisorApp>()
        assertNotNull(app.logFeed)
        val p = app.packageManager.getPackageInfo(app.packageName, 4 or 2 or 1 or 8)
        val names = (p.services.orEmpty().toList() + p.receivers.orEmpty() + p.activities.orEmpty()).map { it.name }.filter { it.startsWith("com.macedonga") }
        names.forEach { Class.forName(it) }
    }
}
