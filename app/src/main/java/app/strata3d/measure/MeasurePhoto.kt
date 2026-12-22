package app.strata3d.measure

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import app.strata3d.capture.camera.CameraGeometry
import app.strata3d.capture.camera.LensData
import app.strata3d.capture.format.Intrinsics
import java.io.File
import java.io.IOException
import kotlin.math.hypot
import kotlin.math.max

/** A photo to measure in, upright. */
class MeasurePhoto(val bitmap: Bitmap, val gray: GrayImage, val guess: LensGuess) {

    companion object {
        /**
         * Reads a photo. [lens] is the camera it was just taken with; for other photos the lens is taken from the file.
         * Blocking: call off the main thread.
         */
        fun load(file: File, lens: LensData?): MeasurePhoto {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, size)
            if (size.outWidth <= 0 || size.outHeight <= 0) throw IOException("not a picture")
            var sample = 1
            while (max(size.outWidth, size.outHeight) / sample > LARGEST) sample *= 2
            val stored = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException("not a picture")
            val exif = ExifInterface(file)
            val (k, uncertainty) = lensOf(size.outWidth, size.outHeight, exif, lens)
            val turn = exif.rotationDegrees
            val bitmap = if (turn == 0) stored
            else Bitmap.createBitmap(stored, 0, 0, stored.width, stored.height, Matrix().apply { postRotate(turn.toFloat()) }, false).also { if (it !== stored) stored.recycle() }
            return MeasurePhoto(bitmap, grayOf(bitmap), LensGuess(upright(k.scaledTo(if (turn % 180 == 0) bitmap.width else bitmap.height, if (turn % 180 == 0) bitmap.height else bitmap.width), turn), uncertainty))
        }

        private fun lensOf(w: Int, h: Int, exif: ExifInterface, lens: LensData?): Pair<Intrinsics, Double> {
            lens?.intrinsics(w, h)?.let { return it.first to PUBLISHED }
            val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
            if (focal35 <= 0) return CameraGeometry.assumedIntrinsics(w, h) to ASSUMED
            val f = focal35 / FILM_DIAGONAL_MM * hypot(w.toDouble(), h.toDouble())
            return Intrinsics(f, f, (w - 1) / 2.0, (h - 1) / 2.0, w, h) to FROM_FILE
        }

        /** The lens for the photo turned clockwise by [turn] degrees. */
        internal fun upright(k: Intrinsics, turn: Int): PhotoLens {
            val f = (k.fx + k.fy) / 2
            return when (turn) {
                90 -> PhotoLens(f, k.height - 1 - k.cy, k.cx)
                180 -> PhotoLens(f, k.width - 1 - k.cx, k.height - 1 - k.cy)
                270 -> PhotoLens(f, k.cy, k.width - 1 - k.cx)
                else -> PhotoLens(f, k.cx, k.cy)
            }
        }

        private fun grayOf(bitmap: Bitmap): GrayImage {
            val w = bitmap.width; val h = bitmap.height
            val out = ByteArray(w * h)
            val row = IntArray(w)
            for (y in 0 until h) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val c = row[x]
                    out[y * w + x] = ((77 * (c shr 16 and 0xFF) + 150 * (c shr 8 and 0xFF) + 29 * (c and 0xFF)) shr 8).toByte()
                }
            }
            return GrayImage(w, h, out)
        }

        /** Longest side in pixels; larger photos are read smaller. */
        private const val LARGEST = 4200
        private const val FILM_DIAGONAL_MM = 43.27
        /** How far the focal length may be off, as a share. Focusing on something close changes it by 2 to 3 %. */
        private const val PUBLISHED = 0.03
        private const val FROM_FILE = 0.06
        private const val ASSUMED = 0.25
    }
}
