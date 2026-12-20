package com.macedonga.visor

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import org.robolectric.Robolectric

/** The phone's own content (texts, calls, contacts) as given rows: [rows] answers a query by its uri and arguments, null for no cursor. */
class Table : ContentProvider() {
    var rows: (Uri, List<String>) -> List<Map<String, Any?>>? = { _, _ -> null }
    var file: ByteArray = ByteArray(0)

    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? {
        val found = rows(uri, args.orEmpty().toList()) ?: return null
        return MatrixCursor(projection!!).apply { found.forEach { row -> addRow(projection.map { row[it] }) } }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        File.createTempFile("table", null).let { it.writeBytes(file); ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        fun at(authority: String, rows: (Uri, List<String>) -> List<Map<String, Any?>>?): Table =
            Robolectric.buildContentProvider(Table::class.java).create(authority).get().also { it.rows = rows }
    }
}
