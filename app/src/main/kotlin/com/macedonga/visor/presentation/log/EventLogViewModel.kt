package com.macedonga.visor.presentation.log

import android.content.Context
import android.net.Uri
import android.os.Build
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.presentation.theme.Visor
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

@HiltViewModel
class EventLogViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: EventLogRepository,
    private val login: LoginRepository,
) : ViewModel() {
    val lines: StateFlow<List<String>> = log.lines

    /** The log as a file for mail or chat, with the last Meta login's Bloks trace: every call, request and failure of it. */
    suspend fun file(): File {
        val text = log.text()
        return withContext(Dispatchers.IO) {
            File(context.cacheDir, "log/visor-log.txt").apply {
                parentFile?.mkdirs()
                writeText(report(text, login.trace()))
            }
        }
    }

    /** The log into the file the save window made. */
    suspend fun save(uri: Uri) {
        val text = log.text()
        withContext(Dispatchers.IO) {
            checkNotNull(context.contentResolver.openOutputStream(uri)) { "the file could not be opened" }.use { it.write(report(text, login.trace()).toByteArray()) }
        }
    }

    fun note(text: String) = log.add(text)

    fun clear() = log.clear()
}

/** What the log came from: the first line of the file. */
internal fun head(): String {
    val webView = WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "unknown"
    // A work profile or Samsung's Secure Folder is another user: what Visor saves there, the main gallery never shows.
    val user = android.os.Process.myUid() / 100_000
    return "Visor ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, WebView $webView" +
        if (user != 0) ", user $user" else ""
}

/** The log as a text file, headed by what it came from. */
private fun report(text: String, trace: String?): String =
    head() + "\n\n" + text + "\n" + (trace?.let { "\n--- Bloks trace of the last Meta login ---\n$it" } ?: "")
