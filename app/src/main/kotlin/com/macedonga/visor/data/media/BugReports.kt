package com.macedonga.visor.data.media

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.proto.meta.wearable.bugreporter.RequestBugReportResponse
import com.macedonga.visor.data.proto.meta.wearable.bugreporter.bugReportParams
import com.macedonga.visor.data.proto.meta.wearable.bugreporter.requestBugReport
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** svc7006 wearables_bug_reporter: asks the glasses for a bug report, and saves the zip airship brings to Download/Visor. */
@Singleton
class BugReports @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val notes: MediaNotes,
) {
    /** Gets each bug report zip before it goes to Download/Visor. */
    @Volatile
    var reader: ((File) -> Unit)? = null

    /** [mode] is BugReportParams.mode (field 6.1), null for the glasses' default. */
    fun request(mode: Int?) {
        val id = UUID.randomUUID().toString()
        val request = requestBugReport {
            caller = "Meta AI"
            callerUid = 1
            description = ""
            sessionId = id
            metaData["bug_category_label"] = "visor"
            metaData["is_constellation"] = "false"
            metaData["bug_report_id"] = id
            if (mode != null) this.params = bugReportParams { if (mode != 0) this.mode = mode }
        }
        connection.submit {
            it.sendOnService(
                SVC,
                MT_REQUEST_BUG_REPORT,
                request.toByteArray()
            )
        }
        notes.say("Asked the glasses for a bug report. It comes over airship: minutes over Bluetooth, seconds over Wi-Fi.")
    }

    /** What the glasses said on [SVC]. */
    fun onMessage(data: ServiceData) {
        when (data.messageType) {
            MT_REQUEST_BUG_REPORT_RESPONSE -> {
                val answer = RequestBugReportResponse.parseFrom(data.payload)
                notes.say(if (answer.status == RequestBugReportResponse.Status.SUCCESS) "The glasses are making a bug report" else "The glasses refused the bug report: ${answer.errorMessage}")
            }

            else -> notes.say(
                "Bug reporter: type ${data.messageType}, ${data.payload.size} bytes " + data.payload.toHexString(
                    0,
                    minOf(24, data.payload.size)
                )
            )
        }
    }

    /** A zip airship brought on [NAMESPACE_BUGREPORT]: read, saved and deleted, whatever happens. */
    fun keep(received: Received) {
        try {
            reader?.let { read -> runCatching { read(received.file) }.onFailure { notes.say("Could not read the bug report: ${it.message}") } }
            save(received)
        } catch (error: Exception) {
            notes.say("Could not save the bug report: ${error.message}")
        } finally {
            received.file.delete()
        }
    }

    private fun save(received: Received) {
        val name = "Visor_bugreport_" + NAME.format(ZonedDateTime.now()) + ".zip"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Visor")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            values
        )
            ?: error("Downloads would not take it")
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out ->
                received.file.inputStream().use { it.copyTo(out) }
            }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            )
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        notes.say("Saved the glasses' bug report, ${received.offer.size.sizeWords()}, to Download/Visor/$name" + if (received.verified) "" else " (checksum did not match)")
    }

    companion object {
        const val SVC = 7006
        private const val MT_REQUEST_BUG_REPORT = 1
        private const val MT_REQUEST_BUG_REPORT_RESPONSE = 2

        private val NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}
