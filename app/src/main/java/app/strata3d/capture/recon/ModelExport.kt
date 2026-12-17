package app.strata3d.capture.recon

import app.strata3d.model.TexturedObj
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exports a built model (`model/` with model.obj, model.mtl and colour images) for other apps (approved mockups 2–3):
 * - **GLB:** one file, colours inside; glTF is +y up and in metres, so a sized model (millimetres, +z up) is turned and
 *   scaled and opens at its real size; an unsized one keeps its numbers. Materials are unlit (the colours are photos).
 * - **OBJ (.zip):** the model, its materials and colour images as they are.
 * [glb] and [writeGlb] are pure (model in, bytes out) and unit-tested; the zip is plain java.io.
 */
object ModelExport {

    enum class Format(val extension: String, val mime: String) { GLB("glb", "model/gltf-binary"), OBJ_ZIP("zip", "application/zip") }

    class Cancelled : Exception()

    /** The built model has no geometry to export (missing, empty or without triangles). */
    class EmptyModelException(message: String) : IOException(message)

    /** Files of a built model, in the order they are written. */
    fun files(modelDir: File): List<File> {
        val mtl = File(modelDir, "model.mtl")
        val textures = if (mtl.isFile) mtl.bufferedReader().use { TexturedObj.parseMtl(it) }.values.distinct() else emptyList()
        return listOf(File(modelDir, "model.obj"), mtl).filter { it.isFile } + textures.map { File(modelDir, it) }.filter { it.isFile }
    }

    /** Approximate output size, for the export sheet. */
    fun estimateBytes(modelDir: File, format: Format): Long {
        val all = files(modelDir)
        val images = all.filter { it.extension.equals("png", true) || it.extension.equals("jpg", true) }.sumOf { it.length() }
        val obj = File(modelDir, "model.obj").length()
        return when (format) {
            // Measured on a 29k-triangle model: GLB geometry (20 bytes per corner) is about 2/3 of the OBJ text; the
            // zip deflates the OBJ to about 28 %. Images are stored as they are.
            Format.GLB -> images + obj * 2 / 3
            Format.OBJ_ZIP -> images + obj * 7 / 25 + File(modelDir, "model.mtl").length()
        }
    }

    /** Writes [format] for the model in [modelDir] to [out]. [progress] gets 0–100; returning false cancels. */
    fun write(modelDir: File, format: Format, out: OutputStream, progress: (Int) -> Boolean) {
        val obj = File(modelDir, "model.obj")
        if (!obj.isFile || obj.length() == 0L) throw EmptyModelException("no model at ${obj.path}")
        when (format) {
            Format.GLB -> {
                val textures = File(modelDir, "model.mtl").takeIf { it.isFile }?.bufferedReader()?.use { TexturedObj.parseMtl(it) }.orEmpty()
                if (!progress(5)) throw Cancelled()
                val model = obj.bufferedReader().use { TexturedObj.parse(it, textures) }
                if (model.triangleCount == 0) throw EmptyModelException("${obj.path} has no triangles")
                if (!progress(40)) throw Cancelled()
                // The colour images are streamed from their files, not held in memory (they are most of the file).
                val images = model.parts.mapNotNull { it.texture }.distinct().map { name ->
                    val f = File(modelDir, name)
                    if (!f.isFile) throw FileNotFoundException("colour image ${f.path} is missing")
                    GlbImage(name, f.length()) { f.inputStream() }
                }
                if (!progress(70)) throw Cancelled()
                writeGlb(model, images, out) { if (!progress(70)) throw Cancelled() }
                progress(100)
            }
            Format.OBJ_ZIP -> {
                val files = files(modelDir)
                val total = files.sumOf { it.length() }.coerceAtLeast(1)
                var done = 0L
                ZipOutputStream(out).use { zip ->
                    for (f in files) {
                        zip.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { input ->
                            val buf = ByteArray(1 shl 16)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                zip.write(buf, 0, n); done += n
                                if (!progress((done * 100 / total).toInt())) throw Cancelled()
                            }
                        }
                        zip.closeEntry()
                    }
                }
            }
        }
    }

    /** A colour image to embed in a GLB: its file name in the model, its size, and how to read it. */
    class GlbImage(val name: String, val size: Long, val open: () -> InputStream)

    /**
     * A GLB file: one mesh with a primitive per material, each with its PNG colour image embedded. Positions are
     * converted from the app's frame (+z up) to glTF's (+y up): (x, y, z) → (x, z, −y), and from millimetres to metres
     * when the model is sized. Texture v is flipped (glTF's origin is the image's top-left).
     */
    fun glb(model: TexturedObj, images: Map<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().also { out ->
            writeGlb(model, images.map { (name, bytes) -> GlbImage(name, bytes.size.toLong()) { bytes.inputStream() } }, out)
        }.toByteArray()

    /**
     * Writes the GLB of [glb] to [out] as it goes: the layout is worked out first, then the geometry and the images
     * (read from [images] one at a time) are streamed, so the file is never held in memory whole. [checkpoint] is
     * called between images; it may throw to stop.
     */
    fun writeGlb(model: TexturedObj, images: List<GlbImage>, out: OutputStream, checkpoint: () -> Unit = {}) {
        val views = StringBuilder(); val accessors = StringBuilder(); val prims = StringBuilder()
        val imageList = images.map { it.name }
        var viewCount = 0; var accCount = 0
        var binSize = 0L
        fun align(n: Long) = (n + 3) / 4 * 4
        fun view(length: Long, target: Int?): Int {
            val offset = align(binSize); binSize = offset + length
            if (viewCount > 0) views.append(',')
            views.append("{\"buffer\":0,\"byteOffset\":$offset,\"byteLength\":$length${target?.let { ",\"target\":$it" } ?: ""}}")
            return viewCount++
        }
        val scale = if (model.millimetres) 0.001f else 1f
        // Pass 1: the layout and the JSON (bounds need every position).
        for ((pi, part) in model.parts.withIndex()) {
            val n = part.positions.size / 3
            if (n == 0) continue
            val min = FloatArray(3) { Float.MAX_VALUE }; val max = FloatArray(3) { -Float.MAX_VALUE }
            for (i in 0 until n) forCorner(part, i, scale) { k, q -> min[k] = minOf(min[k], q); max[k] = maxOf(max[k], q) }
            val pv = view(n * 12L, 34962); val tv = view(n * 8L, 34962)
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
        val imageViews = images.map { view(it.size, null) }
        binSize = align(binSize)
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
            append("\"accessors\":[$accessors],\"bufferViews\":[$views],\"buffers\":[{\"byteLength\":$binSize}]}")
        }.toByteArray(Charsets.UTF_8).let { j -> j + ByteArray((4 - j.size % 4) % 4) { 0x20 } }
        val total = 12L + 8 + json.size + 8 + binSize
        if (total > Int.MAX_VALUE) throw IOException("model too large for one GLB file ($total bytes)")

        // Pass 2: header, JSON chunk, then the binary chunk streamed in the layout above.
        val head = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
        head.putInt(0x46546C67).putInt(2).putInt(total.toInt()).putInt(json.size).putInt(0x4E4F534A)
        out.write(head.array(), 0, 20)
        out.write(json)
        head.clear(); head.putInt(binSize.toInt()).putInt(0x004E4942)
        out.write(head.array(), 0, 8)
        var written = 0L
        fun padTo4() { while (written % 4 != 0L) { out.write(0); written++ } }
        val chunk = ByteBuffer.allocate(CHUNK).order(ByteOrder.LITTLE_ENDIAN)
        fun drain() { out.write(chunk.array(), 0, chunk.position()); written += chunk.position(); chunk.clear() }
        for (part in model.parts) {
            val n = part.positions.size / 3
            if (n == 0) continue
            padTo4()
            for (i in 0 until n) {
                if (chunk.remaining() < 12) drain()
                forCorner(part, i, scale) { _, q -> chunk.putFloat(q) }
            }
            drain()
            for (i in 0 until n) {
                if (chunk.remaining() < 8) drain()
                chunk.putFloat(part.uvs[2 * i]); chunk.putFloat(1f - part.uvs[2 * i + 1])
            }
            drain()
        }
        val buf = ByteArray(CHUNK)
        for (img in images) {
            checkpoint()
            padTo4()
            var copied = 0L
            img.open().use { input ->
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); copied += n
                }
            }
            if (copied != img.size) throw IOException("colour image ${img.name} changed while exporting ($copied of ${img.size} bytes)")
            written += copied
        }
        padTo4()
        check(written == binSize) { "GLB body is $written bytes, laid out as $binSize" }
    }

    /** Corner [i] of [part] in glTF's frame, one coordinate [k] at a time. */
    private inline fun forCorner(part: TexturedObj.Part, i: Int, scale: Float, f: (k: Int, q: Float) -> Unit) {
        f(0, part.positions[3 * i] * scale)
        f(1, part.positions[3 * i + 2] * scale)
        f(2, -part.positions[3 * i + 1] * scale)
    }

    private const val CHUNK = 64 * 1024
}
