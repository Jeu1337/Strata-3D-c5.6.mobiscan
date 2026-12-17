package app.strata3d.capture.recon

import app.strata3d.model.GltfParser
import app.strata3d.model.LengthUnit
import app.strata3d.model.TexturedObj
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipInputStream

class ModelExportTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A 10 mm wide, 20 mm tall upright square (+z up), textured. */
    private val obj = "# Strata:3D length unit: mm\nmtllib model.mtl\nv -5 0 0\nv 5 0 0\nv 5 0 20\nv -5 0 20\n" +
        "vt 0 0\nvt 1 0\nvt 1 1\nvt 0 1\nusemtl m\nf 1/1 2/2 3/3\nf 1/1 3/3 4/4\n"
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

    @Test fun `GLB is valid, y-up, and in metres for a sized model`() {
        val model = TexturedObj.parse(obj.reader().buffered(), mapOf("m" to "m.png"))
        val glb = ModelExport.glb(model, mapOf("m.png" to png))
        val head = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, head.getInt(0))            // "glTF"
        assertEquals(2, head.getInt(4))
        assertEquals(glb.size, head.getInt(8))
        assertEquals(0, head.getInt(12) % 4)                 // JSON chunk padded
        val mesh = GltfParser.parse(glb.inputStream(), glb.size.toLong())
        assertEquals(2, mesh.triangleCount)
        assertEquals(LengthUnit.METER, mesh.unit)
        assertEquals(0.010f, mesh.bounds.sizeX, 1e-6f)       // x stays x
        assertEquals(0.020f, mesh.bounds.sizeZ, 1e-6f)       // exported +y up, read back upright: height on +z again
        assertEquals(0f, mesh.bounds.sizeY, 1e-6f)
        assertEquals(0f, mesh.bounds.minZ, 1e-6f)
        val raw = GltfParser.parse(glb.inputStream(), glb.size.toLong(), upright = false)
        assertEquals(0.020f, raw.bounds.sizeY, 1e-6f)        // in the file itself: +y up, as glTF requires
        val json = String(glb, 20, head.getInt(12))
        assertTrue(json.contains("\"mimeType\":\"image/png\""))
        assertTrue(json.contains("KHR_materials_unlit"))
    }

    @Test fun `OBJ zip holds the model, materials and colour images`() {
        val dir = tmp.newFolder("model")
        File(dir, "model.obj").writeText(obj)
        File(dir, "model.mtl").writeText("newmtl m\nmap_Kd m.png\n")
        File(dir, "m.png").writeBytes(png)
        File(dir, "preview.png").writeBytes(png)              // not part of the export
        val out = ByteArrayOutputStream()
        var last = 0
        ModelExport.write(dir, ModelExport.Format.OBJ_ZIP, out) { last = it; true }
        val names = ZipInputStream(out.toByteArray().inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertEquals(listOf("model.obj", "model.mtl", "m.png"), names)
        assertEquals(100, last)
    }

    /** Two textured materials (one image of an odd length, so padding matters), one untextured, one sized model. */
    private val multi = "# Strata:3D length unit: mm\nmtllib model.mtl\nv -5 0 0\nv 5 0 0\nv 5 0 20\nv -5 0 20\nv 0 7 3\n" +
        "vt 0 0\nvt 1 0\nvt 1 1\nvt 0 1\nusemtl a\nf 1/1 2/2 3/3\nf 1/1 3/3 4/4\nusemtl b\nf 2/2 5/3 3/4\n" +
        "usemtl plain\nf 1 2 5\nf 5 4 1 2\n"
    private val pngB = ByteArray(1001) { (it * 7).toByte() }

    @Test fun `streamed GLB is byte for byte the GLB of 0_9_0`() {
        val textures = mapOf("a" to "a.png", "b" to "b.png")
        for (text in listOf(obj, multi, multi.removePrefix("# Strata:3D length unit: mm\n"))) {
            val model = TexturedObj.parse(text.reader().buffered(), textures + ("m" to "m.png"))
            val images = model.parts.mapNotNull { it.texture }.distinct().associateWith { if (it == "b.png") pngB else png }
            assertArrayEquals(legacyGlb(model, images), ModelExport.glb(model, images))
        }
    }

    @Test fun `GLB from the model folder matches and reads back`() {
        val dir = tmp.newFolder("multi")
        File(dir, "model.obj").writeText(multi)
        File(dir, "model.mtl").writeText("newmtl a\nmap_Kd a.png\nnewmtl b\nmap_Kd b.png\nnewmtl plain\n")
        File(dir, "a.png").writeBytes(png); File(dir, "b.png").writeBytes(pngB)
        val out = ByteArrayOutputStream()
        ModelExport.write(dir, ModelExport.Format.GLB, out) { true }
        val model = TexturedObj.parse(multi.reader().buffered(), mapOf("a" to "a.png", "b" to "b.png"))
        assertArrayEquals(legacyGlb(model, mapOf("a.png" to png, "b.png" to pngB)), out.toByteArray())
        val mesh = GltfParser.parse(out.toByteArray().inputStream(), out.size().toLong())
        assertEquals(model.triangleCount, mesh.triangleCount)
    }

    @Test fun `a missing, empty or faceless model is refused in every format`() {
        for (format in ModelExport.Format.entries) {
            val missing = tmp.newFolder()
            assertThrows(ModelExport.EmptyModelException::class.java) { ModelExport.write(missing, format, ByteArrayOutputStream()) { true } }
            val empty = tmp.newFolder().also { File(it, "model.obj").writeText("") }
            assertThrows(ModelExport.EmptyModelException::class.java) { ModelExport.write(empty, format, ByteArrayOutputStream()) { true } }
        }
        val faceless = tmp.newFolder().also { File(it, "model.obj").writeText("v 0 0 0\nv 1 0 0\nv 0 1 0\n") }
        assertThrows(ModelExport.EmptyModelException::class.java) {
            ModelExport.write(faceless, ModelExport.Format.GLB, ByteArrayOutputStream()) { true }
        }
    }

    @Test fun `a missing colour image fails the GLB`() {
        val dir = tmp.newFolder("noimage")
        File(dir, "model.obj").writeText(obj)
        File(dir, "model.mtl").writeText("newmtl m\nmap_Kd m.png\n")
        assertThrows(java.io.FileNotFoundException::class.java) { ModelExport.write(dir, ModelExport.Format.GLB, ByteArrayOutputStream()) { true } }
    }

    @Test fun `a late cancel stops the GLB`() {
        val dir = tmp.newFolder("late")
        File(dir, "model.obj").writeText(obj)
        File(dir, "model.mtl").writeText("newmtl m\nmap_Kd m.png\n")
        File(dir, "m.png").writeBytes(png)
        assertThrows(ModelExport.Cancelled::class.java) { ModelExport.write(dir, ModelExport.Format.GLB, ByteArrayOutputStream()) { it < 70 } }
    }

    /** ModelExport.glb as released in 0.9.0 (the whole file in memory), kept as the reference for the streamed one. */
    private fun legacyGlb(model: TexturedObj, images: Map<String, ByteArray>): ByteArray {
        val bin = ByteArrayOutputStream()
        val views = StringBuilder(); val accessors = StringBuilder(); val prims = StringBuilder()
        val imageList = images.keys.toList()
        var viewCount = 0; var accCount = 0
        fun pad(to: Int = 4) { while (bin.size() % to != 0) bin.write(0) }
        fun view(bytes: ByteArray, target: Int?): Int {
            pad(); val offset = bin.size(); bin.write(bytes)
            if (viewCount > 0) views.append(',')
            views.append("{\"buffer\":0,\"byteOffset\":$offset,\"byteLength\":${bytes.size}${target?.let { ",\"target\":$it" } ?: ""}}")
            return viewCount++
        }
        val scale = if (model.millimetres) 0.001f else 1f
        for ((pi, part) in model.parts.withIndex()) {
            val n = part.positions.size / 3
            if (n == 0) continue
            val pos = ByteBuffer.allocate(n * 12).order(ByteOrder.LITTLE_ENDIAN)
            val min = FloatArray(3) { Float.MAX_VALUE }; val max = FloatArray(3) { -Float.MAX_VALUE }
            for (i in 0 until n) {
                val q = floatArrayOf(part.positions[3 * i] * scale, part.positions[3 * i + 2] * scale, -part.positions[3 * i + 1] * scale)
                for (k in 0..2) { pos.putFloat(q[k]); min[k] = minOf(min[k], q[k]); max[k] = maxOf(max[k], q[k]) }
            }
            val uv = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) { uv.putFloat(part.uvs[2 * i]); uv.putFloat(1f - part.uvs[2 * i + 1]) }
            val pv = view(pos.array(), 34962); val tv = view(uv.array(), 34962)
            if (accCount > 0) accessors.append(',')
            accessors.append(String.format(Locale.ROOT,
                "{\"bufferView\":%d,\"componentType\":5126,\"count\":%d,\"type\":\"VEC3\",\"min\":[%s,%s,%s],\"max\":[%s,%s,%s]}," +
                    "{\"bufferView\":%d,\"componentType\":5126,\"count\":%d,\"type\":\"VEC2\"}",
                pv, n, min[0], min[1], min[2], max[0], max[1], max[2], tv, n))
            val pa = accCount; accCount += 2
            val texture = part.texture?.let { imageList.indexOf(it) }?.takeIf { it >= 0 }
            if (pi > 0 && prims.isNotEmpty()) prims.append(',')
            prims.append("{\"attributes\":{\"POSITION\":$pa,\"TEXCOORD_0\":${pa + 1}},\"material\":${texture ?: imageList.size}}")
        }
        val imageViews = imageList.map { view(images.getValue(it), null) }
        pad()
        val materials = imageList.indices.joinToString(",") { i ->
            "{\"pbrMetallicRoughness\":{\"baseColorTexture\":{\"index\":$i},\"metallicFactor\":0,\"roughnessFactor\":1},\"extensions\":{\"KHR_materials_unlit\":{}}}"
        }.let { if (it.isEmpty()) it else "$it," } + "{\"pbrMetallicRoughness\":{\"baseColorFactor\":[0.8,0.8,0.8,1],\"metallicFactor\":0,\"roughnessFactor\":1}}"
        val json = buildString {
            append("{\"asset\":{\"version\":\"2.0\",\"generator\":\"Strata:3D\"},\"extensionsUsed\":[\"KHR_materials_unlit\"],")
            append("\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0}],")
            append("\"meshes\":[{\"primitives\":[$prims]}],\"materials\":[$materials],")
            if (imageList.isNotEmpty()) {
                append("\"textures\":[${imageList.indices.joinToString(",") { "{\"sampler\":0,\"source\":$it}" }}],")
                append("\"samplers\":[{\"magFilter\":9729,\"minFilter\":9987}],")
                append("\"images\":[${imageViews.joinToString(",") { "{\"bufferView\":$it,\"mimeType\":\"image/png\"}" }}],")
            }
            append("\"accessors\":[$accessors],\"bufferViews\":[$views],\"buffers\":[{\"byteLength\":${bin.size()}}]}")
        }.toByteArray(Charsets.UTF_8).let { j -> j + ByteArray((4 - j.size % 4) % 4) { 0x20 } }
        val body = bin.toByteArray()
        val out = ByteBuffer.allocate(12 + 8 + json.size + 8 + body.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(out.capacity())
        out.putInt(json.size).putInt(0x4E4F534A).put(json)
        out.putInt(body.size).putInt(0x004E4942).put(body)
        return out.array()
    }

    @Test(expected = ModelExport.Cancelled::class) fun `cancel stops the export`() {
        val dir = tmp.newFolder("model2")
        File(dir, "model.obj").writeText(obj)
        File(dir, "model.mtl").writeText("newmtl m\nmap_Kd m.png\n")
        File(dir, "m.png").writeBytes(png)
        ModelExport.write(dir, ModelExport.Format.GLB, ByteArrayOutputStream()) { false }
    }
}
