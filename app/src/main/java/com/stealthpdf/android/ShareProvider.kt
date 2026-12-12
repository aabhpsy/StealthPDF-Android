package com.stealthpdf.android

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.stealthpdf.core.FileNames
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands a single PDF to another app when the user taps Share. Files are copied into a
 * dedicated folder first, and only that folder can be read, so nothing else is exposed.
 */
class ShareProvider : ContentProvider() {

    override fun onCreate() = true

    private fun fileFor(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException()
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        val f = FileNames.childOf(shareDir(ctx), name) ?: throw FileNotFoundException()
        if (!f.isFile) throw FileNotFoundException()
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val f = fileFor(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> f.name
                OpenableColumns.SIZE -> f.length()
                else -> null
            }
        }.toTypedArray())
        return c
    }

    override fun getType(uri: Uri) = "application/pdf"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        fun authority(ctx: Context) = ctx.packageName + ".share"
        fun shareDir(ctx: Context) = File(ctx.cacheDir, "share")

        /** Opens the system share sheet for one or more PDFs. */
        fun share(ctx: android.app.Activity, files: List<File>) {
            ctx.busy("Getting ready to share…", {
                val dir = shareDir(ctx).apply { deleteRecursively(); mkdirs() }
                files.map { f ->
                    val copy = File(dir, f.name)
                    f.copyTo(copy, overwrite = true)
                    Uri.parse("content://${authority(ctx)}/${Uri.encode(copy.name)}")
                }
            }) { r ->
                r.onSuccess { openChooser(ctx, files, ArrayList(it)) }.onFailure { ctx.info("Couldn't share", it.friendly()) }
            }
        }

        private fun openChooser(ctx: Context, files: List<File>, uris: ArrayList<Uri>) {
            val send = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            send.type = "application/pdf"
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // Grants also need ClipData so every receiving app can read every file.
            val clip = android.content.ClipData.newRawUri(files.first().name, uris[0])
            for (u in uris.drop(1)) clip.addItem(android.content.ClipData.Item(u))
            send.clipData = clip
            ctx.startActivity(Intent.createChooser(send, "Share PDF").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}
