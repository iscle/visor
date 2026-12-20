package com.macedonga.visor.domain.repository.log

import java.io.File

/** The event log as a report: headed by the app and phone it came from, with the last Meta login's Bloks trace. */
interface LogExportRepository {
    /** What the log came from: the report's first line. */
    fun head(): String

    /** The report as a file for mail or chat. */
    suspend fun file(): File

    /** The report into the file at [uri], the one the save window made. */
    suspend fun save(uri: String)
}
