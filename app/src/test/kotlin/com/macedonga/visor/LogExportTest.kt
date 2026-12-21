package com.macedonga.visor

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.log.DefaultLogExportRepository
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The log report, moved out of its ViewModel, still says the same. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class LogExportTest {
    private inline fun <reified T> fake(vararg values: Pair<String, Any?>): T = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, _ ->
        values.toMap().let { if (m.name in it) it[m.name] else error("not faked: ${m.name}") }
    } as T

    @Test fun `the report is headed by the app, then the log, then the login's trace`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val export = DefaultLogExportRepository(context, fake<EventLogRepository>("text" to "line one"), fake<LoginRepository>("trace" to "call 1"), ioDispatcher = Dispatchers.IO)
        val text = export.file().readText()
        assertTrue(text, text.startsWith(export.head() + "\n\nline one\n"))
        assertTrue(text.endsWith("--- Bloks trace of the last Meta login ---\ncall 1"))
        val saved = File(context.cacheDir, "saved.txt")
        export.save(Uri.fromFile(saved).toString())
        assertEquals(text, saved.readText())
    }

    @Test fun `no login, no trace`() = runBlocking {
        val export = DefaultLogExportRepository(ApplicationProvider.getApplicationContext(), fake<EventLogRepository>("text" to "x"), fake<LoginRepository>("trace" to null), ioDispatcher = Dispatchers.IO)
        assertTrue(!export.file().readText().contains("Bloks trace"))
    }
}
