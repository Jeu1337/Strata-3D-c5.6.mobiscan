package app.strata3d.capture.camera

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraInfo
import app.strata3d.capture.format.Intrinsics
import app.strata3d.capture.format.IntrinsicsSource

/** What the phone publishes about the lens of a bound camera. */
class LensData private constructor(
    val cameraId: String,
    private val activeW: Int,
    private val activeH: Int,
    private val pixelArrayW: Int?,
    val focalMm: Double?,
    val sensorWidthMm: Double?,
    val sensorHeightMm: Double?,
    private val calibration: FloatArray?,
) {
    /** The lens as numbers for a photo stored with [w] × [h] pixels; null when the phone publishes too little. */
    fun intrinsics(w: Int, h: Int): Pair<Intrinsics, IntrinsicsSource>? =
        CameraGeometry.intrinsics(w, h, activeW, activeH, pixelArrayW, focalMm, sensorWidthMm, calibration)

    companion object {
        @SuppressLint("UnsafeOptInUsageError")
        fun of(camera: CameraInfo): LensData {
            val c2 = Camera2CameraInfo.from(camera)
            val active = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val physical = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            return LensData(
                cameraId = c2.cameraId,
                activeW = active?.width() ?: 0,
                activeH = active?.height() ?: 0,
                pixelArrayW = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.width,
                focalMm = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.toDouble(),
                sensorWidthMm = physical?.width?.toDouble(),
                sensorHeightMm = physical?.height?.toDouble(),
                calibration = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION),
            )
        }
    }
}
