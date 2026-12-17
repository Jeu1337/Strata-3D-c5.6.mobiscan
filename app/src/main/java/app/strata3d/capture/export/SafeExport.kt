package app.strata3d.capture.export

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Writes an export to its destination so that it never ends as an empty or half-written file (issue #7): the bytes
 * are counted, made durable and checked against what the destination stored before the export counts as done; on any
 * failure, cancellation included, the destination file is removed again.
 *
 * Pure java.io (unit-tested); [DocumentDestination] is the Android side for a file the user picked.
 */
object SafeExport {

    /** Where an export goes. [open] is called once; [discard] removes whatever was created, also after a failed [open]. */
    interface Destination {
        /** For logs. */
        val label: String
        fun open(): Sink
        /** Bytes the destination now holds, or null when it can't tell reliably (for example a cloud drive). */
        fun storedSize(): Long?
        /** Removes the destination file; false if it could not be removed. Never throws. */
        fun discard(): Boolean
    }

    /** An open destination. [commit] makes the written bytes durable and closes it; [abort] closes it as failed. */
    interface Sink {
        val stream: OutputStream
        fun commit()
        /** Never throws. */
        fun abort()
    }

    /** The export wrote nothing, or the destination doesn't hold what was written. */
    class IncompleteException(message: String) : IOException(message)

    /**
     * Opens [destination], runs [write] and checks the result. Returns the bytes written. Any exception or error from
     * [write] (cancellation, out of memory, a full disk, a refused destination) is rethrown after the destination has
     * been closed and removed; so is a result of fewer than [minBytes] bytes or a size the destination disagrees with.
     * [write] may close the stream it gets (a zip does): that only flushes it.
     */
    fun write(destination: Destination, minBytes: Long = 1, write: (OutputStream) -> Unit): Long {
        var sink: Sink? = null
        var committed = false
        try {
            val s = destination.open().also { sink = it }
            val counter = CountingOutputStream(s.stream)
            write(counter)
            counter.flush()
            if (counter.count < minBytes) throw IncompleteException("wrote ${counter.count} bytes to ${destination.label}")
            s.commit()
            committed = true
            val stored = destination.storedSize()
            if (stored != null && stored != counter.count) {
                throw IncompleteException("${destination.label} holds $stored bytes of ${counter.count}")
            }
            return counter.count
        } catch (t: Throwable) {
            if (!committed) sink?.abort()
            if (!destination.discard()) t.addSuppressed(IOException("could not remove ${destination.label}"))
            throw t
        }
    }

    /** Counts what passes through; [close] only flushes, so the destination is closed by [Sink.commit] alone. */
    class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun close() = flush()
    }

    /** A plain file (the share cache, tests). */
    class FileDestination(private val file: File) : Destination {
        override val label: String get() = file.path
        override fun open(): Sink {
            val fos = FileOutputStream(file)
            val buffered = fos.buffered(BUFFER)
            return object : Sink {
                override val stream: OutputStream = buffered
                override fun commit() {
                    buffered.flush()
                    fos.fd.sync()
                    buffered.close()
                }
                override fun abort() { runCatching { buffered.close() } }
            }
        }
        override fun storedSize(): Long = file.length()
        override fun discard(): Boolean = !file.exists() || file.delete()
    }

    const val BUFFER = 256 * 1024
}
