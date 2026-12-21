package com.macedonga.visor.data.log

import android.content.Context
import android.os.Build
import android.os.Process
import android.webkit.WebView
import androidx.core.net.toUri
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.domain.repository.log.LogExportRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

@Singleton
class DefaultLogExportRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: EventLogRepository,
    private val login: LoginRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : LogExportRepository {
    override fun head(): String {
        val webView =
            WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" }
                ?: "unknown"
        // A work profile or Samsung's Secure Folder is another user: what Visor saves there, the main gallery never shows.
        val user = Process.myUid() / 100_000
        return "Visor ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, WebView $webView" +
                if (user != 0) ", user $user" else ""
    }

    override suspend fun file(): File {
        val text = report()
        return withContext(ioDispatcher) {
            File(context.cacheDir, "log/visor-log.txt").apply {
                parentFile?.mkdirs()
                writeText(text)
            }
        }
    }

    override suspend fun save(uri: String) {
        val text = report()
        withContext(ioDispatcher) {
            checkNotNull(context.contentResolver.openOutputStream(uri.toUri())) { "the file could not be opened" }.use {
                it.write(
                    text.toByteArray()
                )
            }
        }
    }

    private fun report(): String {
        val trace = login.trace()
        return head() + "\n\n" + log.text() + "\n" + (trace?.let { "\n--- Bloks trace of the last Meta login ---\n$it" }
            ?: "")
    }
}
