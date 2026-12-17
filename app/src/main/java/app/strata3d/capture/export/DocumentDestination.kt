package app.strata3d.capture.export

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.SyncFailedException

/**
 * A file the user picked with Android's "save as" picker (a content URI), for [SafeExport].
 *
 * - Opens with "wt" (write, truncate) and falls back to "w" for providers that refuse "wt"; the picker's file is new,
 *   so both start empty.
 * - [SafeExport.Sink.commit] flushes, syncs to disk where the provider gives a real file, reports an error the
 *   provider signalled on its side, then closes. [SafeExport.Sink.abort] closes with an error, so a provider that
 *   uploads on close (a cloud drive) drops the file instead of keeping a partial one.
 * - The stored size is checked only for the phone's own storage, where it is reliable; a cloud provider may still be
 *   uploading and report 0 or nothing, so there it is only logged.
 * - [discard] deletes the document; failing that, it is emptied, so at least no half-written file is left.
 */
class DocumentDestination(context: Context, private val uri: Uri) : SafeExport.Destination {

    private val resolver: ContentResolver = context.contentResolver
    override val label: String get() = "${uri.authority}/…${uri.lastPathSegment?.takeLast(40)}"

    override fun open(): SafeExport.Sink {
        val afd = openForWrite()
        val raw = afd.createOutputStream()
        val buffered = raw.buffered(SafeExport.BUFFER)
        val pfd = afd.parcelFileDescriptor
        return object : SafeExport.Sink {
            override val stream: OutputStream = buffered
            override fun commit() {
                buffered.flush()
                if (raw is FileOutputStream) {
                    try { raw.fd.sync() } catch (e: SyncFailedException) { /* a pipe: nothing to sync */ }
                }
                pfd.checkError()   // throws if the provider closed its side with an error
                buffered.close()
            }
            override fun abort() {
                runCatching { pfd.closeWithError("export failed") }
                runCatching { buffered.close() }
            }
        }
    }

    private fun openForWrite(): AssetFileDescriptor {
        var last: Exception? = null
        for (mode in arrayOf("wt", "w")) {
            try {
                resolver.openAssetFileDescriptor(uri, mode)?.let { return it }
            } catch (e: FileNotFoundException) {
                last = e
            } catch (e: IllegalArgumentException) {   // some providers reject an unsupported mode this way
                last = e
            } catch (e: UnsupportedOperationException) {
                last = e
            }
            Log.w(TAG, "open $label with \"$mode\" failed", last)
        }
        throw FileNotFoundException("cannot open $label for writing").apply { last?.let { initCause(it) } }
    }

    override fun storedSize(): Long? {
        val size = runCatching {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize }?.takeIf { it >= 0 }
        }.getOrNull() ?: runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()
        if (uri.authority in LOCAL_AUTHORITIES) return size
        Log.i(TAG, "$label reports ${size ?: "no"} size (not checked: not the phone's own storage)")
        return null
    }

    override fun discard(): Boolean {
        val deleted = runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            .onFailure { Log.w(TAG, "could not delete $label", it) }.getOrDefault(false)
        if (deleted) return true
        // The provider won't delete it: empty it at least (a no-op where it already is).
        runCatching { resolver.openOutputStream(uri, "wt")?.close() }
        return false
    }

    companion object {
        private const val TAG = "DocumentDestination"
        /** The phone's own storage, where the stored size is known as soon as the file is closed. */
        private val LOCAL_AUTHORITIES = setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "com.android.providers.media.documents",
        )
    }
}
