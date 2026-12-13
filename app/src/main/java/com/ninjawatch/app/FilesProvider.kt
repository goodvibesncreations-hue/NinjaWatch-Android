package com.ninjawatch.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

// Hands the wardrive files to other apps (SHARE) as files, read-only, one at a
// time and only with the permission the share grants. Text in the share
// intent itself is capped near 1 MB by Android, which a busy day's file passes.
//   content://com.ninjawatch.app.files/wardrive/<name>.csv
class FilesProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.ninjawatch.app.files"
        fun uriFor(f: File): Uri = Uri.parse("content://$AUTHORITY/wardrive/" + Uri.encode(f.name))
    }

    private fun fileOf(uri: Uri): File {
        val dir = File(context!!.filesDir, "wardrive")
        val seg = uri.pathSegments
        if (seg.size != 2 || seg[0] != "wardrive") throw FileNotFoundException()
        val f = File(dir, seg[1])
        if (f.canonicalFile.parentFile != dir.canonicalFile || !f.isFile) throw FileNotFoundException()
        return f
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "text/csv"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, sel: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = fileOf(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } })
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, sel: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<out String>?) = 0
}
