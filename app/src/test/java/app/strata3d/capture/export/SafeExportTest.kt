package app.strata3d.capture.export

import app.strata3d.capture.recon.ModelExport
import app.strata3d.model.GltfParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Issue #7: an export never leaves an empty or half-written file behind. */
class SafeExportTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun target() = File(tmp.root, "out.bin")

    @Test fun `a good export is kept and its size returned`() {
        val f = target()
        val n = SafeExport.write(SafeExport.FileDestination(f)) { it.write(ByteArray(300_000) { 1 }) }
        assertEquals(300_000L, n)
        assertEquals(300_000L, f.length())
    }

    @Test fun `a writer that closes the stream (a zip) still commits`() {
        val f = target()
        SafeExport.write(SafeExport.FileDestination(f)) { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("a.txt")); z.write("hello".toByteArray()); z.closeEntry() }
        }
        val names = ZipInputStream(f.inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertEquals(listOf("a.txt"), names)
    }

    @Test fun `nothing written - the empty file is removed`() {
        val f = target()
        assertThrows(SafeExport.IncompleteException::class.java) { SafeExport.write(SafeExport.FileDestination(f)) { } }
        assertFalse(f.exists())
    }

    @Test fun `a failure half-way removes the partial file and is rethrown`() {
        val f = target()
        val e = assertThrows(IOException::class.java) {
            SafeExport.write(SafeExport.FileDestination(f)) { it.write(ByteArray(1000)); throw IOException("disk full") }
        }
        assertEquals("disk full", e.message)
        assertFalse(f.exists())
    }

    @Test fun `an error (out of memory) also removes the file`() {
        val f = target()
        assertThrows(OutOfMemoryError::class.java) {
            SafeExport.write(SafeExport.FileDestination(f)) { it.write(1); throw OutOfMemoryError("test") }
        }
        assertFalse(f.exists())
    }

    @Test fun `a cancelled model export removes the file`() {
        val dir = tmp.newFolder("model")
        File(dir, "model.obj").writeText("v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n")
        val f = target()
        assertThrows(ModelExport.Cancelled::class.java) {
            SafeExport.write(SafeExport.FileDestination(f)) { out -> ModelExport.write(dir, ModelExport.Format.GLB, out) { it < 40 } }
        }
        assertFalse(f.exists())
    }

    @Test fun `an empty model gives no file, in either format`() {
        val dir = tmp.newFolder("empty").also { File(it, "model.obj").writeText("") }
        for (format in ModelExport.Format.entries) {
            val f = File(tmp.root, "out.${format.extension}")
            assertThrows(ModelExport.EmptyModelException::class.java) {
                SafeExport.write(SafeExport.FileDestination(f)) { out -> ModelExport.write(dir, format, out) { true } }
            }
            assertFalse(f.exists())
        }
    }

    @Test fun `a model export through SafeExport reads back`() {
        val dir = tmp.newFolder("tri")
        File(dir, "model.obj").writeText("v 0 0 0\nv 1 0 0\nv 0 1 0\nv 0 0 1\nf 1 2 3\nf 1 3 4\n")
        val f = File(tmp.root, "tri.glb")
        val n = SafeExport.write(SafeExport.FileDestination(f)) { out -> ModelExport.write(dir, ModelExport.Format.GLB, out) { true } }
        assertEquals(f.length(), n)
        assertEquals(2, GltfParser.parse(f.inputStream(), f.length()).triangleCount)
    }

    /** A destination that records what happened to it. */
    private class Fake(val stored: Long?, val openFails: Boolean = false, val discardWorks: Boolean = true) : SafeExport.Destination {
        val bytes = ByteArrayOutputStream()
        var committed = false; var aborted = false; var discarded = false
        override val label = "fake"
        override fun open(): SafeExport.Sink {
            if (openFails) throw IOException("refused")
            return object : SafeExport.Sink {
                override val stream: OutputStream = bytes
                override fun commit() { committed = true }
                override fun abort() { aborted = true }
            }
        }
        override fun storedSize() = stored
        override fun discard(): Boolean { discarded = true; return discardWorks }
    }

    @Test fun `the destination holding less than was written counts as a failure`() {
        val d = Fake(stored = 0)
        assertThrows(SafeExport.IncompleteException::class.java) { SafeExport.write(d) { it.write(ByteArray(10)) } }
        assertTrue(d.committed); assertFalse(d.aborted); assertTrue(d.discarded)
    }

    @Test fun `an unknown stored size (a cloud drive) is accepted`() {
        val d = Fake(stored = null)
        assertEquals(10L, SafeExport.write(d) { it.write(ByteArray(10)) })
        assertTrue(d.committed); assertFalse(d.discarded)
    }

    @Test fun `a destination that can't be opened is still removed`() {
        val d = Fake(stored = null, openFails = true)
        assertThrows(IOException::class.java) { SafeExport.write(d) { it.write(1) } }
        assertTrue(d.discarded)
    }

    @Test fun `a failure aborts the sink, and a removal that fails is reported with it`() {
        val d = Fake(stored = null, discardWorks = false)
        val e = assertThrows(IllegalStateException::class.java) { SafeExport.write(d) { it.write(1); throw IllegalStateException("x") } }
        assertTrue(d.aborted); assertFalse(d.committed)
        assertEquals(1, e.suppressed.size)
    }
}
