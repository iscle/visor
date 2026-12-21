package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.ImportFailure
import com.macedonga.visor.domain.model.media.Transfer
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Brings captures from the glasses to the phone. */
interface MediaImportRepository {
    val captures: StateFlow<List<Capture>>
    val transfers: StateFlow<List<Transfer>>
    val saved: StateFlow<Int>
    val problem: StateFlow<ImportFailure?>

    /** Wi-Fi Direct failed and the captures are coming the slow way: the glasses can take minutes to start. */
    val overBluetooth: StateFlow<Boolean>
    val importing: StateFlow<Boolean>

    /** Handles being imported now or waiting their turn. */
    val inFlight: StateFlow<Set<String>>

    /** What each capture brought to this phone became, and its originals. */
    val index: GalleryIndexRepository

    /** What is on the glasses and not on this phone, nor deleted from it: what "import all new" brings. */
    val fresh: StateFlow<List<Capture>>

    /** Each in-flight capture's import as a fraction that never goes back, by handle; null before it moves. */
    val progress: StateFlow<Map<String, Float?>>

    /** Preview JPEGs on this phone, by asset id. */
    val previews: StateFlow<Map<String, File>>

    /** Ask for the list again. Captures are updated in place, so nothing flickers. */
    fun refresh()
    fun importAllNew()
    fun import(captures: List<Capture>)

    /** Let go of an import in flight, Bluetooth back as it was: the setup needs the glasses to itself. */
    suspend fun stop()

    /**
     * Asks the glasses for a bug report on svc7006; the zip comes over airship to Download/Visor.
     * [mode] is BugReportParams.mode (field 6.1), null for the glasses' default.
     */
    fun requestBugReport(mode: Int? = null)
}
