package gov.oregon.odem.signalprobe

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.OutputStream

/**
 * Files in Downloads/SignalProbe. Saving again under a name this app already saved replaces that
 * file instead of adding "name (1)", so a drive's ZIP stays one file through every auto-save and the
 * final export. A save is written to a hidden new file first and only then takes the name, so a
 * phone that dies mid-save keeps the previous copy.
 */
object Downloads {
    private val FOLDER = Environment.DIRECTORY_DOWNLOADS + "/SignalProbe/"
    private val COLLECTION: Uri get() = MediaStore.Downloads.EXTERNAL_CONTENT_URI

    fun save(ctx: Context, name: String, mime: String, write: (OutputStream) -> Unit): Uri? {
        val cr = ctx.contentResolver
        val uri = cr.insert(COLLECTION, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$name.saving")
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, FOLDER)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: return null
        try {
            cr.openOutputStream(uri)!!.use(write)
        } catch (t: Throwable) {
            cr.delete(uri, null, null); throw t
        }
        find(ctx, name)?.let { cr.delete(it, null, null) }
        cr.update(uri, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.IS_PENDING, 0)
        }, null, null)
        return uri
    }

    /** This app's file of that name in Downloads/SignalProbe, if there is one. */
    fun find(ctx: Context, name: String): Uri? =
        ctx.contentResolver.query(COLLECTION, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?", arrayOf(name, FOLDER), null
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(COLLECTION, c.getLong(0)) else null }

    fun delete(ctx: Context, name: String) {
        find(ctx, name)?.let { ctx.contentResolver.delete(it, null, null) }
    }
}
