package app.strata3d.parts.cad

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The triangle formats. All of them are written in millimetres. [checkpoint] is called now and then and may throw to
 * stop. STEP has its own [StepWriter].
 */
internal object MeshWriters {

    fun stl(mesh: SolidMesh, out: OutputStream, checkpoint: () -> Unit) {
        // The header must not begin with "solid", which marks a text STL.
        out.write("Strata:3D binary STL, millimetres".toByteArray(Charsets.US_ASCII).copyOf(80))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(mesh.faceCount).array())
        val normal = DoubleArray(3)
        blocks(mesh.faceCount, 50, out, checkpoint) { f, b ->
            if (!mesh.normal(f, normal)) normal.fill(0.0)
            for (n in normal) b.putFloat(n.toFloat())
            for (k in 0 until 3) for (q in 0 until 3) b.putFloat(mesh.points[mesh.faces[f * 3 + k] * 3 + q].toFloat())
            b.putShort(0)
        }
    }

    fun ply(mesh: SolidMesh, out: OutputStream, checkpoint: () -> Unit) {
        out.write(
            ("ply\nformat binary_little_endian 1.0\ncomment Strata:3D, millimetres\nelement vertex ${mesh.pointCount}\n" +
                "property float x\nproperty float y\nproperty float z\nelement face ${mesh.faceCount}\n" +
                "property list uchar int vertex_indices\nend_header\n").toByteArray(Charsets.US_ASCII),
        )
        blocks(mesh.pointCount, 12, out, checkpoint) { i, b -> for (q in 0 until 3) b.putFloat(mesh.points[i * 3 + q].toFloat()) }
        blocks(mesh.faceCount, 13, out, checkpoint) { f, b -> b.put(3); for (k in 0 until 3) b.putInt(mesh.faces[f * 3 + k]) }
    }

    fun obj(mesh: SolidMesh, out: OutputStream, checkpoint: () -> Unit) {
        val t = TextOut(out)
        t.text("# Strata:3D, millimetres\n")
        for (i in 0 until mesh.pointCount) {
            if (i and 0xFFFF == 0) checkpoint()
            t.text("v ").real(mesh.points[i * 3]).text(" ").real(mesh.points[i * 3 + 1]).text(" ").real(mesh.points[i * 3 + 2]).text("\n")
        }
        for (f in 0 until mesh.faceCount) {
            if (f and 0xFFFF == 0) checkpoint()
            t.text("f ").int(mesh.faces[f * 3] + 1).text(" ").int(mesh.faces[f * 3 + 1] + 1).text(" ").int(mesh.faces[f * 3 + 2] + 1).text("\n")
        }
        t.flush()
    }

    /** One 3DFACE per triangle, as AutoCAD R12 text: the version every CAD program reads. DXF R12 can't name its unit. */
    fun dxf(mesh: SolidMesh, out: OutputStream, checkpoint: () -> Unit) {
        val t = TextOut(out)
        t.text("999\nStrata:3D, millimetres\n0\nSECTION\n2\nHEADER\n9\n\$ACADVER\n1\nAC1009\n0\nENDSEC\n0\nSECTION\n2\nENTITIES\n")
        for (f in 0 until mesh.faceCount) {
            if (f and 0xFFFF == 0) checkpoint()
            t.text("0\n3DFACE\n8\nSCAN\n")
            for (corner in 0 until 4) {   // a triangle repeats its last corner
                val p = mesh.faces[f * 3 + minOf(corner, 2)] * 3
                for (q in 0 until 3) t.int(10 * (q + 1) + corner).text("\n").real(mesh.points[p + q]).text("\n")
            }
        }
        t.text("0\nENDSEC\n0\nEOF\n")
        t.flush()
    }

    fun threeMf(mesh: SolidMesh, out: OutputStream, checkpoint: () -> Unit) {
        // The caller owns [out]: finish the archive without closing it.
        val zip = ZipOutputStream(out)
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        fun entry(name: String, write: (TextOut) -> Unit) {
            zip.putNextEntry(ZipEntry(name))
            TextOut(zip).also(write).flush()
            zip.closeEntry()
        }
        entry("[Content_Types].xml") {
            it.text(
                "$XML<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                    "<Default Extension=\"model\" ContentType=\"application/vnd.ms-package.3dmanufacturing-3dmodel+xml\"/></Types>",
            )
        }
        entry("_rels/.rels") {
            it.text(
                "$XML<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rel0\" " +
                    "Target=\"/3D/3dmodel.model\" Type=\"http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel\"/></Relationships>",
            )
        }
        entry("3D/3dmodel.model") { t ->
            t.text("$XML<model unit=\"millimeter\" xml:lang=\"en-US\" xmlns=\"http://schemas.microsoft.com/3dmanufacturing/core/2015/02\">")
            t.text("<metadata name=\"Application\">Strata:3D</metadata><resources><object id=\"1\" type=\"model\"><mesh><vertices>")
            for (i in 0 until mesh.pointCount) {
                if (i and 0xFFFF == 0) checkpoint()
                t.text("<vertex x=\"").real(mesh.points[i * 3]).text("0\" y=\"").real(mesh.points[i * 3 + 1])
                    .text("0\" z=\"").real(mesh.points[i * 3 + 2]).text("0\"/>")
            }
            t.text("</vertices><triangles>")
            for (f in 0 until mesh.faceCount) {
                if (f and 0xFFFF == 0) checkpoint()
                t.text("<triangle v1=\"").int(mesh.faces[f * 3]).text("\" v2=\"").int(mesh.faces[f * 3 + 1])
                    .text("\" v3=\"").int(mesh.faces[f * 3 + 2]).text("\"/>")
            }
            t.text("</triangles></mesh></object></resources><build><item objectid=\"1\"/></build></model>")
        }
        zip.finish()
        zip.flush()
    }

    private inline fun blocks(count: Int, bytes: Int, out: OutputStream, checkpoint: () -> Unit, write: (Int, ByteBuffer) -> Unit) {
        val block = ByteBuffer.allocate(bytes * BLOCK).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            write(i, block)
            if (!block.hasRemaining() || i == count - 1) {
                checkpoint()
                out.write(block.array(), 0, block.position())
                block.clear()
            }
        }
    }

    private const val BLOCK = 2000
    private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
}
