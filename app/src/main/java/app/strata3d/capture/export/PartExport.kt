package app.strata3d.capture.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import app.strata3d.capture.format.CaptureStore
import app.strata3d.model.Mesh
import app.strata3d.model.ModelScale
import app.strata3d.parts.PartModel
import app.strata3d.parts.PartReport
import app.strata3d.parts.Vec3
import app.strata3d.parts.cad.CadFormat
import app.strata3d.parts.cad.Deviation
import app.strata3d.parts.cad.SolidMesh
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exports a part in millimetres: as one file for CAD programs and slicers, or together with what Claude 3D Builds needs
 * to rebuild it exactly (the dimensions as text, a picture with their numbers, and photos of the real part).
 */
object PartExport {

    private const val TAG = "PartExport"
    private const val DIR = "exports"
    private const val PHOTOS = 8
    /** Enough to read small details, and well below the size limits of a chat. */
    private const val PHOTO_LONG_EDGE = 2000
    private const val PHOTO_QUALITY = 88
    private const val ZIP_MIME = "application/zip"

    class Part(
        /** File name without an extension. */
        val name: String,
        val mesh: Mesh,
        val scale: ModelScale,
        val dimensions: PartModel,
        /** Where the model file is, when it is one this app built: its photos are next to it. */
        val modelFile: File?,
    )

    /** "bracket" for "bracket.obj". The models this app builds are all called "model", which says nothing. */
    fun nameFor(fileName: String): String {
        val base = fileName.substringBeforeLast('.').replace(Regex("""[^\p{L}\p{N}._-]+"""), "-").trim('-', '.')
        return if (base.isEmpty() || base == "model") "part" else base
    }

    /** An emptied private folder for files that are about to be shared. */
    private fun shareDir(context: Context): File =
        File(context.cacheDir, DIR).apply { mkdirs(); listFiles()?.forEach { it.deleteRecursively() } }

    /** How a part is saved for other programs: [faces] is the largest number of triangles. */
    class CadOptions(val format: CadFormat, val faces: Int, zip: Boolean) {
        val zip = zip && format.canBeZipped

        fun fileName(name: String) = if (zip) "$name-${format.extension}.zip" else "$name.${format.extension}"
        val mime: String get() = if (zip) ZIP_MIME else format.mime
    }

    /** What was written: the number of triangles, and how far they are from the scan when there are fewer than it has. */
    class CadResult(val faces: Int, val deviation: Deviation?)

    fun writeCad(part: Part, options: CadOptions, out: OutputStream): CadResult {
        val full = SolidMesh.of(part.mesh, part.scale.mmPerUnit)
        val mesh = CadFormat.reduced(full, options.faces)
        val deviation = if (mesh === full) null else Deviation.between(full, mesh)
        if (!options.zip) {
            options.format.write(mesh, part.name, out)
        } else {
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("${part.name}.${options.format.extension}"))
                options.format.write(mesh, part.name, zip)
                zip.closeEntry()
            }
        }
        Log.i(TAG, "${options.format}: ${mesh.faceCount} of ${full.faceCount} triangles, deviation ${deviation?.typical} / ${deviation?.largest} mm")
        return CadResult(mesh.faceCount, deviation)
    }

    /** The file of [writeCad] in the private share folder. */
    fun cadForSharing(context: Context, part: Part, options: CadOptions): Pair<File, CadResult> {
        val file = File(shareDir(context), options.fileName(part.name))
        lateinit var result: CadResult
        SafeExport.write(SafeExport.FileDestination(file)) { result = writeCad(part, options, it) }
        return file to result
    }

    /** The package as one .zip in the private share folder. */
    fun zippedPackageForSharing(context: Context, part: Part, view: Bitmap?): List<File> {
        val files = packageForSharing(context, part, view)
        val zip = File(files[0].parentFile, "${part.name}.zip")
        SafeExport.write(SafeExport.FileDestination(zip)) { writeZip(files, it) }
        files.forEach { it.delete() }
        return listOf(zip)
    }

    /** All files of the package in the private share folder, the STL first. [view] is recycled. */
    fun packageForSharing(context: Context, part: Part, view: Bitmap?): List<File> {
        val dir = shareDir(context)
        val files = ArrayList<File>()
        val stl = File(dir, "${part.name}.stl")
        SafeExport.write(SafeExport.FileDestination(stl)) { writeCad(part, CadOptions(CadFormat.STL, Int.MAX_VALUE, zip = false), it) }
        files += stl
        val picture = view?.let { bitmap ->
            File(dir, "${part.name}-numbers.png").also { file ->
                try {
                    FileOutputStream(file).buffered().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG encoding failed") }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        val photos = photos(part.modelFile).mapIndexedNotNull { i, source -> copyPhoto(source, File(dir, "photo-%02d.jpg".format(java.util.Locale.ROOT, i + 1))) }
        val b = part.mesh.bounds
        val size = Vec3(part.scale.toMm(b.sizeX.toDouble()), part.scale.toMm(b.sizeY.toDouble()), part.scale.toMm(b.sizeZ.toDouble()))
        val text = File(dir, "${part.name}-dimensions.txt")
        text.writeText(PartReport.write(part.name, part.dimensions, part.scale, size, stl.name, picture?.name, photos.size))
        files += text
        picture?.let { files += it }
        files += photos
        Log.i(TAG, "package: ${files.joinToString { "${it.name} ${it.length()}" }}")
        return files
    }

    /** Puts [files] into one .zip. */
    fun writeZip(files: List<File>, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            for (file in files) {
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(zip, SafeExport.BUFFER) }
                zip.closeEntry()
            }
        }
    }

    /** A chooser for [files] with every app that takes them: messengers, cloud drives, file managers, Claude. */
    fun shareIntent(context: Context, files: List<File>): Intent = Intent.createChooser(sendIntent(context, files), null)

    /** A new e-mail with [files] attached, in the e-mail app the user prefers. */
    fun mailIntent(context: Context, files: List<File>, subject: String, text: String): Intent =
        sendIntent(context, files).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
            // The selector decides who can receive this: only apps that write e-mails. Android would match the type of the
            // files against it as well, and no e-mail app declares one for mailto.
            type = null
            selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        }

    /** [files] with temporary read access for the receiving app only. */
    private fun sendIntent(context: Context, files: List<File>): Intent {
        val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).setType(mimeOf(files[0])).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        send.clipData = ClipData.newRawUri(files[0].name, uris[0]).apply { for (u in uris.drop(1)) addItem(ClipData.Item(u)) }
        return send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun mimeOf(file: File): String =
        if (file.extension == "zip") ZIP_MIME else CadFormat.entries.firstOrNull { it.extension == file.extension }?.mime ?: "*/*"

    /** Photos spread evenly over the capture [modelFile] was built from (…/captures/<id>/model/model.obj). */
    private fun photos(modelFile: File?): List<File> {
        val capture = modelFile?.parentFile?.parentFile ?: return emptyList()
        if (capture.parentFile?.name != CaptureStore.DIR) return emptyList()
        val all = File(capture, CaptureStore.IMAGES).listFiles { f -> f.extension.equals("jpg", ignoreCase = true) }?.sortedBy { it.name }.orEmpty()
        return if (all.size <= PHOTOS) all else List(PHOTOS) { all[it * all.size / PHOTOS] }
    }

    /** A smaller, upright copy without the photo's metadata (place, time). Null when the photo can't be read. */
    private fun copyPhoto(source: File, target: File): File? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, options)
        val longEdge = maxOf(options.outWidth, options.outHeight)
        if (longEdge <= 0) throw IOException("not an image")
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (longEdge / (options.inSampleSize * 2) >= PHOTO_LONG_EDGE) options.inSampleSize *= 2
        val decoded = BitmapFactory.decodeFile(source.path, options) ?: throw IOException("could not be decoded")
        val factor = minOf(1f, PHOTO_LONG_EDGE.toFloat() / maxOf(decoded.width, decoded.height))
        val matrix = Matrix().apply {
            setScale(factor, factor)
            postRotate(ExifInterface(source.path).rotationDegrees.toFloat())
        }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        try {
            FileOutputStream(target).buffered().use { if (!upright.compress(Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, it)) throw IOException("JPEG encoding failed") }
        } finally {
            if (upright !== decoded) upright.recycle()
            decoded.recycle()
        }
        target
    } catch (e: IOException) {
        Log.w(TAG, "photo ${source.name} left out", e)
        target.delete()
        null
    }
}
