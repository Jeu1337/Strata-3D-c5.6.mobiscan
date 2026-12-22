package app.strata3d.capture

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import app.strata3d.capture.camera.CameraGeometry
import app.strata3d.capture.camera.DeviceGuards
import app.strata3d.capture.format.CaptureStore
import app.strata3d.capture.format.FrameRecord
import app.strata3d.capture.format.Intrinsics
import java.io.File
import java.io.IOException
import kotlin.math.hypot

/** Copies photos that were taken with another app into a finished capture. Blocking: call off the main thread. */
object PhotoImport {
    /** [skipped] photos couldn't be read, or there was no space for them. */
    class Result(val added: Int, val skipped: Int)

    fun add(resolver: ContentResolver, store: CaptureStore, id: String, photos: List<Uri>): Result {
        val dir = store.dirOf(id)
        val end = store.end(dir)
        var index = end.lastIndex
        for (photo in photos) {
            val file = File(dir, CaptureStore.imageName(index + 1))
            try {
                if (dir.usableSpace < DeviceGuards.MIN_FREE_TO_CONTINUE) throw IOException("storage is almost full")
                copy(resolver, photo, file)
                store.appendFrame(dir, record(file, index + 1, end.session))
                index++
            } catch (e: Exception) {
                Log.e(TAG, "a photo could not be added", e)
                file.delete()
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "a photo is too large", e)
                file.delete()
            }
        }
        val added = index - end.lastIndex
        if (added > 0) store.writeManifest(dir, end.manifest.copy(frameCount = end.manifest.frameCount + added, updatedAt = System.currentTimeMillis()))
        return Result(added, photos.size - added)
    }

    /** The reconstruction reads JPEG only. A JPEG is copied as it is, anything else is converted; the place is removed. */
    private fun copy(resolver: ContentResolver, photo: Uri, file: File) {
        (resolver.openInputStream(photo) ?: throw IOException("no data")).use { input -> file.outputStream().use { input.copyTo(it) } }
        val isJpeg = file.inputStream().use { it.read() == 0xFF && it.read() == 0xD8 }
        val old = ExifInterface(file)
        if (isJpeg) {
            if (PLACE.none { old.hasAttribute(it) }) return
            for (tag in PLACE) old.setAttribute(tag, null)
            old.saveAttributes()
            return
        }
        val kept = LENS.associateWith { old.getAttribute(it) }
        val bitmap = BitmapFactory.decodeFile(file.path) ?: throw IOException("not a picture")
        try {
            file.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) throw IOException("JPEG encoding failed") }
        } finally {
            bitmap.recycle()
        }
        val new = ExifInterface(file)
        for ((tag, value) in kept) if (value != null) new.setAttribute(tag, value)
        new.saveAttributes()
    }

    private fun record(file: File, index: Int, session: Int): FrameRecord {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, size)
        val w = size.outWidth; val h = size.outHeight
        if (w <= 0 || h <= 0) throw IOException("not a picture")
        val exif = ExifInterface(file)
        val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        val intrinsics = if (focal35 > 0) {
            val f = focal35 / FILM_DIAGONAL_MM * hypot(w.toDouble(), h.toDouble())
            Intrinsics(f, f, (w - 1) / 2.0, (h - 1) / 2.0, w, h)
        } else {
            CameraGeometry.assumedIntrinsics(w, h)
        }
        return FrameRecord(
            index = index, image = CaptureStore.imageName(index), timestampNs = SystemClock.elapsedRealtimeNanos(), pose = null,
            intrinsics = intrinsics, tracking = null, manual = true, rotationDegrees = exif.rotationDegrees, session = session,
        )
    }

    private const val TAG = "PhotoImport"
    private const val QUALITY = 95
    /** Diagonal of a 36 × 24 mm film frame, which 35 mm equivalent focal lengths refer to. */
    private const val FILM_DIAGONAL_MM = 43.27
    private val LENS = listOf(
        ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
    )
    private val PLACE = listOf(
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_SPEED_REF, ExifInterface.TAG_GPS_DEST_LATITUDE, ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_BEARING, ExifInterface.TAG_GPS_DEST_BEARING_REF,
    )
}
