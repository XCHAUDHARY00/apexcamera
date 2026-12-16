package com.example.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.example.model.CapturedMediaInfo
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VideoMediaTarget(
    val uri: Uri,
    val displayName: String,
    val pfd: ParcelFileDescriptor
)

class MediaStoreRepository(private val context: Context) {

    private val resolver = context.contentResolver
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    fun saveProcessedPhoto(
        bitmap: Bitmap,
        tagSuffix: String,
        iso: Int?,
        exposureTimeNs: Long?,
        apertureF: Float,
        focalLengthMm: Float,
        rotationDegrees: Int = 0
    ): CapturedMediaInfo? {
        val timestamp = System.currentTimeMillis()
        val name = "APEX_${fileDateFormat.format(Date(timestamp))}_$tagSuffix.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/ApexCamPro")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val jpegBytes = ByteArrayOutputStream().use { bos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, bos)
                bos.toByteArray()
            }
            resolver.openOutputStream(uri)?.use { out ->
                out.write(jpegBytes)
            }
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                exif.setAttribute(ExifInterface.TAG_MAKE, "ApexCam Pro")
                exif.setAttribute(ExifInterface.TAG_MODEL, android.os.Build.MODEL)
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "ApexCam Pro Photonic Engine")
                exif.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", apertureF))
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, String.format(Locale.US, "%.2f", focalLengthMm))
                iso?.let { exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString()) }
                exposureTimeNs?.let {
                    exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1_000_000_000.0).toString())
                }
                val orientation = when ((rotationDegrees % 360 + 360) % 360) {
                    90 -> ExifInterface.ORIENTATION_ROTATE_90
                    180 -> ExifInterface.ORIENTATION_ROTATE_180
                    270 -> ExifInterface.ORIENTATION_ROTATE_270
                    else -> ExifInterface.ORIENTATION_NORMAL
                }
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                exif.saveAttributes()
            }
            val publish = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)
            CapturedMediaInfo(uri = uri, displayName = name, isVideo = false, isRawDng = false, timestampMs = timestamp)
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    fun saveRawDng(
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
        rawImage: Image,
        orientationDegrees: Int
    ): CapturedMediaInfo? {
        val timestamp = System.currentTimeMillis()
        val name = "APEX_${fileDateFormat.format(Date(timestamp))}_ProRAW.dng"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/ApexCamPro")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                DngCreator(characteristics, captureResult).use { dngCreator ->
                    val exifOrientation = when ((orientationDegrees % 360 + 360) % 360) {
                        90 -> ExifInterface.ORIENTATION_ROTATE_90
                        180 -> ExifInterface.ORIENTATION_ROTATE_180
                        270 -> ExifInterface.ORIENTATION_ROTATE_270
                        else -> ExifInterface.ORIENTATION_NORMAL
                    }
                    dngCreator.setOrientation(exifOrientation)
                    dngCreator.setDescription("ApexCam Pro 12-bit ProRAW Capture")
                    dngCreator.writeImage(out, rawImage)
                }
            }
            val publish = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)
            CapturedMediaInfo(uri = uri, displayName = name, isVideo = false, isRawDng = true, timestampMs = timestamp)
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    fun createVideoTarget(resolutionLabel: String, fps: Int): VideoMediaTarget? {
        val timestamp = System.currentTimeMillis()
        val name = "APEX_${fileDateFormat.format(Date(timestamp))}_${resolutionLabel}_${fps}fps.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/ApexCamPro")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val pfd = resolver.openFileDescriptor(uri, "rw") ?: run {
            resolver.delete(uri, null, null)
            return null
        }
        return VideoMediaTarget(uri = uri, displayName = name, pfd = pfd)
    }

    fun finalizeVideoTarget(target: VideoMediaTarget, success: Boolean): CapturedMediaInfo? {
        try {
            target.pfd.close()
        } catch (_: Exception) {
        }
        return if (success) {
            val publish = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(target.uri, publish, null, null)
            CapturedMediaInfo(
                uri = target.uri,
                displayName = target.displayName,
                isVideo = true,
                isRawDng = false
            )
        } else {
            resolver.delete(target.uri, null, null)
            null
        }
    }
}
