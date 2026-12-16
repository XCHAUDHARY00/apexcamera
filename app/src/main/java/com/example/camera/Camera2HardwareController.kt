package com.example.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.example.model.CameraMode
import com.example.model.CapturedMediaInfo
import com.example.model.ColorGradingParams
import com.example.model.FlashMode
import com.example.model.HardwareCapabilityReport
import com.example.model.OpticalLens
import com.example.model.PhotoCaptureFormat
import com.example.model.ProManualParams
import com.example.model.VideoResolution
import com.example.render.MertensFusionEngine
import com.example.storage.MediaStoreRepository
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

class Camera2HardwareController(
    private val context: Context,
    private val mediaStoreRepository: MediaStoreRepository,
    private val mertensFusionEngine: MertensFusionEngine,
    private val onCapabilitiesDetected: (HardwareCapabilityReport) -> Unit,
    private val onStatusMessage: (String) -> Unit,
    private val onLiveTelemetry: (iso: Int?, shutterNs: Long?) -> Unit
) {

    companion object {
        private const val TAG = "Camera2Hardware"
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val bgThread = HandlerThread("Camera2BgThread").apply { start() }
    private val bgHandler = Handler(bgThread.looper)
    private val sessionExecutor = Executors.newSingleThreadExecutor()

    private var primaryDevice: CameraDevice? = null
    private var primarySession: CameraCaptureSession? = null
    private var primaryPreviewSurface: Surface? = null
    private var primaryPreviewTexture: SurfaceTexture? = null

    private var secondaryDevice: CameraDevice? = null
    private var secondarySession: CameraCaptureSession? = null
    private var secondaryPreviewSurface: Surface? = null
    private var secondaryPreviewTexture: SurfaceTexture? = null

    private var yuvBurstReader: ImageReader? = null
    private var jpegHighResReader: ImageReader? = null
    private var rawSensorReader: ImageReader? = null

    private var currentActiveCameraId: String = "0"
    private var currentCharacteristics: CameraCharacteristics? = null
    private var currentCapabilities = HardwareCapabilityReport()

    private var currentMode = CameraMode.PHOTO
    private var currentLens = OpticalLens.MAIN_1X
    private var currentResolution = VideoResolution.FHD_1080P
    private var currentFps = 30
    private var shutter180Lock = true
    private var currentFlashMode = FlashMode.AUTO
    private var currentProParams = ProManualParams()
    private var currentGrading = ColorGradingParams()

    private val isCapturing = AtomicBoolean(false)

    // Burst collection buffers
    private val burstYuvLock = Any()
    private val collectedBurstBitmaps = mutableListOf<Bitmap>()
    private var burstExpectedCount = 0
    private var burstCaptureCallback: ((CapturedMediaInfo?) -> Unit)? = null
    private var lastCapturedIso: Int? = null
    private var lastCapturedShutterNs: Long? = null

    // RAW DNG pairing buffers
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null
    private var rawCaptureCallback: ((CapturedMediaInfo?) -> Unit)? = null

    fun inspectHardwareCapabilities(): HardwareCapabilityReport {
        val ids = try {
            cameraManager.cameraIdList
        } catch (e: Exception) {
            Log.e(TAG, "Failed listing cameras", e)
            emptyArray()
        }

        var rearMainId = "0"
        var rearUltraWideId: String? = null
        var frontId: String? = null
        var widestFocal = Float.MAX_VALUE
        var mainFocal = 0f

        for (id in ids) {
            val chars = runCatching { cameraManager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val focal = focals?.firstOrNull() ?: 4.0f

            if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                if (frontId == null) frontId = id
            } else if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                if (focal > mainFocal) {
                    mainFocal = focal
                    rearMainId = id
                }
                if (focal < widestFocal) {
                    widestFocal = focal
                    if (id != rearMainId) rearUltraWideId = id
                }
            }
        }

        // Also check physical cameras inside logical rear camera (Nothing Phone 2a LEVEL_3)
        val mainChars = runCatching { cameraManager.getCameraCharacteristics(rearMainId) }.getOrNull()
        if (rearUltraWideId == null && mainChars != null) {
            val physIds = mainChars.physicalCameraIds
            for (pid in physIds) {
                val pChars = runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull() ?: continue
                val pFocal = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                if (pFocal < mainFocal * 0.78f) {
                    rearUltraWideId = pid
                    break
                }
            }
        }

        val level = mainChars?.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
        val levelLabel = when (level) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "LEGACY"
        }

        val caps = mainChars?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val supportsRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        val oisModes = mainChars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        val supportsOis = oisModes.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON)

        val concurrentSupported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && frontId != null) {
            runCatching {
                cameraManager.concurrentCameraIds.any { set ->
                    set.contains(rearMainId) && set.contains(frontId)
                }
            }.getOrDefault(false)
        } else {
            false
        }

        val map = mainChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val maxSize = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width * it.height }
        val maxMp = if (maxSize != null) ((maxSize.width.toLong() * maxSize.height.toLong()) / 1_000_000L).toInt().coerceAtLeast(12) else 50

        val fpsRanges = mainChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
        val supportedFps = buildList {
            if (fpsRanges.any { it.upper >= 24 }) add(24)
            if (fpsRanges.any { it.upper >= 30 }) add(30)
            if (fpsRanges.any { it.upper >= 48 }) add(48)
            if (fpsRanges.any { it.upper >= 60 }) add(60)
        }.ifEmpty { listOf(24, 30) }

        val isoR = mainChars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expR = mainChars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val minFocus = mainChars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10f
        val aperture = mainChars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 1.88f

        val report = HardwareCapabilityReport(
            rearMainId = rearMainId,
            rearUltraWideId = rearUltraWideId,
            frontId = frontId,
            hardwareLevelLabel = levelLabel,
            supportsRaw = supportsRaw,
            supportsOis = supportsOis,
            supportsConcurrentDualCam = concurrentSupported,
            maxPhotoMp = maxMp,
            supportedFpsOptions = supportedFps,
            isoRange = (isoR?.lower ?: 100)..(isoR?.upper ?: 16000),
            exposureTimeRangeNs = (expR?.lower ?: 100_000L)..(expR?.upper ?: 32_000_000_000L),
            minimumFocusDistance = minFocus,
            focalLengthMm = mainFocal.takeIf { it > 0f } ?: 5.4f,
            apertureF = aperture
        )
        currentCapabilities = report
        onCapabilitiesDetected(report)
        return report
    }

    @SuppressLint("MissingPermission")
    fun openCamera(
        primarySurfaceTexture: SurfaceTexture,
        secondarySurfaceTexture: SurfaceTexture?,
        lens: OpticalLens,
        mode: CameraMode,
        resolution: VideoResolution,
        fps: Int,
        shutter180: Boolean,
        photoFormat: PhotoCaptureFormat = PhotoCaptureFormat.SMART_HDR
    ) {
        currentLens = lens
        currentMode = mode
        currentResolution = resolution
        currentFps = fps
        shutter180Lock = shutter180
        primaryPreviewTexture = primarySurfaceTexture
        secondaryPreviewTexture = secondarySurfaceTexture

        closeSessionsAndDevices()

        if (currentCapabilities.rearMainId.isEmpty()) {
            inspectHardwareCapabilities()
        }

        val targetId = when (lens) {
            OpticalLens.ULTRA_WIDE_0_6X -> currentCapabilities.rearUltraWideId ?: currentCapabilities.rearMainId
            OpticalLens.MAIN_1X, OpticalLens.TELE_2X -> currentCapabilities.rearMainId
            OpticalLens.FRONT -> currentCapabilities.frontId ?: currentCapabilities.rearMainId
        }
        currentActiveCameraId = targetId

        try {
            val chars = cameraManager.getCameraCharacteristics(targetId)
            currentCharacteristics = chars
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewSize = choosePreviewSize(map?.getOutputSizes(SurfaceTexture::class.java), resolution)
            primarySurfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            primaryPreviewSurface = Surface(primarySurfaceTexture)

            setupImageReaders(chars, mode, photoFormat)

            cameraManager.openCamera(targetId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    primaryDevice = camera
                    createPrimaryCaptureSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (primaryDevice == camera) primaryDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (primaryDevice == camera) primaryDevice = null
                    onStatusMessage("Camera2 error code $error")
                }
            }, bgHandler)

            // If Dual-Cam Director Mode and hardware supports concurrent front+rear
            if (mode == CameraMode.DUAL && secondarySurfaceTexture != null && currentCapabilities.frontId != null) {
                if (currentCapabilities.supportsConcurrentDualCam) {
                    openSecondaryConcurrentCamera(currentCapabilities.frontId!!, secondarySurfaceTexture, resolution)
                } else {
                    onStatusMessage("Dual-Cam running in single-stream preview (concurrent camera unsupported on this hardware)")
                }
            }
        } catch (e: SecurityException) {
            onStatusMessage("Camera permission required")
        } catch (e: CameraAccessException) {
            onStatusMessage("Camera unavailable: ${e.message}")
        } catch (e: Exception) {
            onStatusMessage("Camera init fallback: ${e.localizedMessage}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSecondaryConcurrentCamera(
        frontId: String,
        frontTexture: SurfaceTexture,
        resolution: VideoResolution
    ) {
        try {
            val chars = cameraManager.getCameraCharacteristics(frontId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val dualSize = choosePreviewSize(
                map?.getOutputSizes(SurfaceTexture::class.java),
                if (resolution == VideoResolution.UHD_4K) VideoResolution.FHD_1080P else resolution
            )
            frontTexture.setDefaultBufferSize(dualSize.width, dualSize.height)
            val surface = Surface(frontTexture)
            secondaryPreviewSurface = surface

            cameraManager.openCamera(frontId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    secondaryDevice = camera
                    val outputs = listOf(OutputConfiguration(surface))
                    val config = SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        outputs,
                        sessionExecutor,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                secondarySession = session
                                runCatching {
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                        addTarget(surface)
                                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                                        set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                                    }
                                    session.setRepeatingRequest(req.build(), null, bgHandler)
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                Log.w(TAG, "Secondary dual cam session configure failed")
                            }
                        }
                    )
                    camera.createCaptureSession(config)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (secondaryDevice == camera) secondaryDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (secondaryDevice == camera) secondaryDevice = null
                }
            }, bgHandler)
        } catch (e: Exception) {
            Log.w(TAG, "Concurrent secondary camera skipped: ${e.message}")
        }
    }

    private fun setupImageReaders(
        chars: CameraCharacteristics,
        mode: CameraMode,
        photoFormat: PhotoCaptureFormat
    ) {
        yuvBurstReader?.close()
        jpegHighResReader?.close()
        rawSensorReader?.close()
        yuvBurstReader = null
        jpegHighResReader = null
        rawSensorReader = null

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return

        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
        val bestJpeg = jpegSizes?.maxByOrNull { it.width * it.height } ?: Size(4000, 3000)
        val burstSize = jpegSizes
            ?.filter { it.width <= 4096 && it.height <= 3072 }
            ?.maxByOrNull { it.width * it.height }
            ?: bestJpeg

        if (mode == CameraMode.PHOTO || mode == CameraMode.PORTRAIT || mode == CameraMode.PRO) {
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val supportsRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)

            when {
                photoFormat == PhotoCaptureFormat.PRORAW_DNG && supportsRaw -> {
                    val rawSize = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }
                    if (rawSize != null) {
                        rawSensorReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2).apply {
                            setOnImageAvailableListener({ reader ->
                                val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                                synchronized(this@Camera2HardwareController) {
                                    pendingRawImage?.close()
                                    pendingRawImage = image
                                    tryFinalizeRawDng()
                                }
                            }, bgHandler)
                        }
                    }
                }
                photoFormat == PhotoCaptureFormat.HIGH_RES_50MP -> {
                    jpegHighResReader = ImageReader.newInstance(bestJpeg.width, bestJpeg.height, ImageFormat.JPEG, 2).apply {
                        setOnImageAvailableListener({ reader ->
                            val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                            handleSingleHighResJpeg(image)
                        }, bgHandler)
                    }
                }
                else -> {
                    yuvBurstReader = ImageReader.newInstance(burstSize.width, burstSize.height, ImageFormat.JPEG, 4).apply {
                        setOnImageAvailableListener({ reader ->
                            val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                            handleBurstJpegImage(image)
                        }, bgHandler)
                    }
                }
            }
        }
    }

    private fun createPrimaryCaptureSession(camera: CameraDevice) {
        val previewSurface = primaryPreviewSurface ?: return
        val outputs = mutableListOf<OutputConfiguration>()
        outputs.add(OutputConfiguration(previewSurface))
        yuvBurstReader?.surface?.let { outputs.add(OutputConfiguration(it)) }
        jpegHighResReader?.surface?.let { outputs.add(OutputConfiguration(it)) }
        rawSensorReader?.surface?.let { outputs.add(OutputConfiguration(it)) }

        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            sessionExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    primarySession = session
                    updateRepeatingPreview()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    onStatusMessage("CaptureSession config failed; falling back to preview-only")
                    if (outputs.size > 1) {
                        val fallbackConfig = SessionConfiguration(
                            SessionConfiguration.SESSION_REGULAR,
                            listOf(OutputConfiguration(previewSurface)),
                            sessionExecutor,
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    primarySession = s
                                    updateRepeatingPreview()
                                }

                                override fun onConfigureFailed(s: CameraCaptureSession) {}
                            }
                        )
                        runCatching { camera.createCaptureSession(fallbackConfig) }
                    }
                }
            }
        )
        try {
            camera.createCaptureSession(config)
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession failed", e)
        }
    }

    fun updateSettings(
        mode: CameraMode,
        lens: OpticalLens,
        fps: Int,
        shutter180: Boolean,
        flashMode: FlashMode,
        proParams: ProManualParams,
        grading: ColorGradingParams
    ) {
        currentMode = mode
        currentLens = lens
        currentFps = fps
        shutter180Lock = shutter180
        currentFlashMode = flashMode
        currentProParams = proParams
        currentGrading = grading
        updateRepeatingPreview()
    }

    private fun updateRepeatingPreview() {
        val camera = primaryDevice ?: return
        val session = primarySession ?: return
        val previewSurface = primaryPreviewSurface ?: return

        try {
            val template = when (currentMode) {
                CameraMode.CINEMATIC, CameraMode.VIDEO, CameraMode.DUAL -> CameraDevice.TEMPLATE_RECORD
                else -> CameraDevice.TEMPLATE_PREVIEW
            }
            val builder = camera.createCaptureRequest(template).apply {
                addTarget(previewSurface)
                applyCommonHardwareControls(this)
            }
            session.setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                    val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                    lastCapturedIso = iso
                    lastCapturedShutterNs = exp
                    onLiveTelemetry(iso, exp)
                }
            }, bgHandler)
        } catch (e: Exception) {
            Log.w(TAG, "updateRepeatingPreview failed: ${e.message}")
        }
    }

    private fun applyCommonHardwareControls(builder: CaptureRequest.Builder) {
        val chars = currentCharacteristics ?: return

        // Disable stock OEM oversharpening & smeared denoising
        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
        if (edgeModes.contains(CameraCharacteristics.EDGE_MODE_OFF)) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        } else if (edgeModes.contains(CameraCharacteristics.EDGE_MODE_FAST)) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        }

        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
        if (nrModes.contains(CameraCharacteristics.NOISE_REDUCTION_MODE_MINIMAL)) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
        }

        // OIS + Video EIS stabilization
        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        if (oisModes.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON)
        }
        if (currentMode == CameraMode.VIDEO || currentMode == CameraMode.CINEMATIC || currentMode == CameraMode.DUAL) {
            val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
            if (videoStabModes.contains(CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON)
            }
        }

        // Lossless 2x in-sensor center crop on 50MP main sensor
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (activeArray != null && currentLens == OpticalLens.TELE_2X) {
            val cropW = activeArray.width() / 2
            val cropH = activeArray.height() / 2
            val left = activeArray.left + (activeArray.width() - cropW) / 2
            val top = activeArray.top + (activeArray.height() - cropH) / 2
            builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
        } else if (activeArray != null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, activeArray)
        }

        // FPS Locking
        val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        if (fpsRanges != null && fpsRanges.isNotEmpty()) {
            val targetUpper = if (currentMode == CameraMode.CINEMATIC || currentMode == CameraMode.VIDEO) currentFps else 30
            val bestRange = fpsRanges
                .filter { it.upper <= targetUpper }
                .maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
                ?: fpsRanges.minByOrNull { abs(it.upper - targetUpper) }
            if (bestRange != null) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bestRange)
            }
        }

        // Exposure: Manual Pro / 180° Shutter Rule / Auto AE with EV compensation
        val isVideoShutterLock = (currentMode == CameraMode.CINEMATIC || currentMode == CameraMode.VIDEO) && shutter180Lock
        if (currentMode == CameraMode.PRO && !currentProParams.isAutoExposure) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            val iso = currentProParams.iso.coerceIn(currentCapabilities.isoRange)
            val expNs = currentProParams.shutterSpeedNs.coerceIn(currentCapabilities.exposureTimeRangeNs)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
        } else if (isVideoShutterLock) {
            // 180° Shutter Rule: 1 / (2 * FPS)
            val ruleShutterNs = (1_000_000_000L / (2 * currentFps.coerceAtLeast(24)))
                .coerceIn(currentCapabilities.exposureTimeRangeNs)
            val supportsManualSensor = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
            if (supportsManualSensor && currentMode == CameraMode.PRO) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ruleShutterNs)
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, lastCapturedIso ?: 200)
            } else {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentProParams.evSteps)
            }
        } else {
            val aeMode = when (currentFlashMode) {
                FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                FlashMode.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentProParams.evSteps)
        }

        // Focus: Manual Focus vs Continuous AF
        if (currentMode == CameraMode.PRO && !currentProParams.isAutoFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            val focusDiopters = currentProParams.manualFocusRatio.coerceIn(0f, 1f) * currentCapabilities.minimumFocusDistance
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDiopters)
        } else {
            val afMode = if (currentMode == CameraMode.VIDEO || currentMode == CameraMode.CINEMATIC) {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
        }

        // White Balance: Kelvin WB vs Auto
        if (currentMode == CameraMode.PRO && !currentProParams.isAutoWhiteBalance) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinToRggbGains(currentProParams.kelvinWb))
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        }
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        val camera = primaryDevice ?: return
        val session = primarySession ?: return
        val previewSurface = primaryPreviewSurface ?: return
        val chars = currentCharacteristics ?: return
        val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return

        val sensorX = (normX.coerceIn(0f, 1f) * activeRect.width()).toInt()
        val sensorY = (normY.coerceIn(0f, 1f) * activeRect.height()).toInt()
        val halfBox = (activeRect.width() * 0.08f).toInt().coerceAtLeast(60)
        val regionRect = Rect(
            (sensorX - halfBox).coerceAtLeast(activeRect.left),
            (sensorY - halfBox).coerceAtLeast(activeRect.top),
            (sensorX + halfBox).coerceAtMost(activeRect.right),
            (sensorY + halfBox).coerceAtMost(activeRect.bottom)
        )
        val metering = arrayOf(MeteringRectangle(regionRect, MeteringRectangle.METERING_WEIGHT_MAX))

        runCatching {
            val triggerBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewSurface)
                applyCommonHardwareControls(this)
                set(CaptureRequest.CONTROL_AF_REGIONS, metering)
                set(CaptureRequest.CONTROL_AE_REGIONS, metering)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            }
            session.capture(triggerBuilder.build(), null, bgHandler)
        }
    }

    fun capturePhoto(
        format: PhotoCaptureFormat,
        grading: ColorGradingParams,
        onComplete: (CapturedMediaInfo?) -> Unit
    ) {
        if (!isCapturing.compareAndSet(false, true)) {
            onComplete(null)
            return
        }
        currentGrading = grading
        val camera = primaryDevice
        val session = primarySession
        if (camera == null || session == null) {
            isCapturing.set(false)
            onComplete(null)
            return
        }

        when (format) {
            PhotoCaptureFormat.PRORAW_DNG -> {
                val rawSurface = rawSensorReader?.surface
                if (rawSurface != null) {
                    captureProRawInternal(camera, session, rawSurface, onComplete)
                } else {
                    onStatusMessage("RAW_SENSOR unsupported on this device; capturing 12-bit Smart HDR JPEG")
                    captureSmartHdrBurstInternal(camera, session, onComplete)
                }
            }
            PhotoCaptureFormat.HIGH_RES_50MP -> {
                captureHighRes50MpInternal(camera, session, onComplete)
            }
            PhotoCaptureFormat.SMART_HDR -> {
                captureSmartHdrBurstInternal(camera, session, onComplete)
            }
        }
    }

    private fun captureSmartHdrBurstInternal(
        camera: CameraDevice,
        session: CameraCaptureSession,
        onComplete: (CapturedMediaInfo?) -> Unit
    ) {
        val readerSurface = yuvBurstReader?.surface
        if (readerSurface == null) {
            isCapturing.set(false)
            onComplete(null)
            return
        }

        synchronized(burstYuvLock) {
            collectedBurstBitmaps.forEach { it.recycle() }
            collectedBurstBitmaps.clear()
            burstExpectedCount = 3
            burstCaptureCallback = onComplete
        }

        val chars = currentCharacteristics
        val evRange = chars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-6, 6)
        val evStep = chars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
        val underSteps = (-1.5f / evStep).roundToInt().coerceIn(evRange.lower, evRange.upper)
        val overSteps = (+1.2f / evStep).roundToInt().coerceIn(evRange.lower, evRange.upper)

        val requests = listOf(underSteps, 0, overSteps).map { evOffset ->
            camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(readerSurface)
                applyCommonHardwareControls(this)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evOffset)
                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }.build()
        }

        try {
            session.captureBurst(requests, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    isCapturing.set(false)
                    onStatusMessage("HDR burst frame dropped")
                }
            }, bgHandler)
        } catch (e: Exception) {
            isCapturing.set(false)
            onComplete(null)
        }
    }

    private fun handleBurstJpegImage(image: Image) {
        val buffer: ByteBuffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        image.close()

        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (bmp == null) {
            isCapturing.set(false)
            burstCaptureCallback?.invoke(null)
            return
        }

        val readyBitmaps: List<Bitmap>? = synchronized(burstYuvLock) {
            collectedBurstBitmaps.add(bmp)
            if (collectedBurstBitmaps.size >= burstExpectedCount) {
                collectedBurstBitmaps.toList().also { collectedBurstBitmaps.clear() }
            } else {
                null
            }
        }

        if (readyBitmaps != null) {
            val cb = burstCaptureCallback
            burstCaptureCallback = null
            try {
                val fused = if (readyBitmaps.size >= 3) {
                    mertensFusionEngine.fuseAndGrade(
                        under = readyBitmaps[0],
                        base = readyBitmaps[1],
                        over = readyBitmaps[2],
                        grading = currentGrading
                    )
                } else {
                    readyBitmaps.first()
                }
                val saved = mediaStoreRepository.saveProcessedPhoto(
                    bitmap = fused,
                    tagSuffix = "SmartHDR",
                    iso = lastCapturedIso,
                    exposureTimeNs = lastCapturedShutterNs,
                    apertureF = currentCapabilities.apertureF,
                    focalLengthMm = currentCapabilities.focalLengthMm,
                    rotationDegrees = getSensorDisplayRotation()
                )
                readyBitmaps.forEach { if (it !== fused) it.recycle() }
                if (!fused.isRecycled) fused.recycle()
                isCapturing.set(false)
                cb?.invoke(saved)
            } catch (e: Exception) {
                readyBitmaps.forEach { it.recycle() }
                isCapturing.set(false)
                cb?.invoke(null)
            }
        }
    }

    private fun captureHighRes50MpInternal(
        camera: CameraDevice,
        session: CameraCaptureSession,
        onComplete: (CapturedMediaInfo?) -> Unit
    ) {
        val readerSurface = jpegHighResReader?.surface
        if (readerSurface == null) {
            isCapturing.set(false)
            onComplete(null)
            return
        }
        burstCaptureCallback = onComplete
        try {
            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(readerSurface)
                applyCommonHardwareControls(this)
                set(CaptureRequest.JPEG_QUALITY, 98.toByte())
            }.build()
            session.capture(req, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    isCapturing.set(false)
                    onComplete(null)
                }
            }, bgHandler)
        } catch (e: Exception) {
            isCapturing.set(false)
            onComplete(null)
        }
    }

    private fun handleSingleHighResJpeg(image: Image) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        image.close()

        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val cb = burstCaptureCallback
        burstCaptureCallback = null
        if (bmp == null) {
            isCapturing.set(false)
            cb?.invoke(null)
            return
        }
        val graded = mertensFusionEngine.gradeSingleBitmap(bmp, currentGrading)
        val saved = mediaStoreRepository.saveProcessedPhoto(
            bitmap = graded,
            tagSuffix = "${currentCapabilities.maxPhotoMp}MP",
            iso = lastCapturedIso,
            exposureTimeNs = lastCapturedShutterNs,
            apertureF = currentCapabilities.apertureF,
            focalLengthMm = currentCapabilities.focalLengthMm,
            rotationDegrees = getSensorDisplayRotation()
        )
        if (bmp !== graded) bmp.recycle()
        if (!graded.isRecycled) graded.recycle()
        isCapturing.set(false)
        cb?.invoke(saved)
    }

    private fun captureProRawInternal(
        camera: CameraDevice,
        session: CameraCaptureSession,
        rawSurface: Surface,
        onComplete: (CapturedMediaInfo?) -> Unit
    ) {
        rawCaptureCallback = onComplete
        try {
            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(rawSurface)
                applyCommonHardwareControls(this)
            }.build()
            session.capture(req, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    synchronized(this@Camera2HardwareController) {
                        pendingRawResult = result
                        tryFinalizeRawDng()
                    }
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    isCapturing.set(false)
                    rawCaptureCallback?.invoke(null)
                    rawCaptureCallback = null
                }
            }, bgHandler)
        } catch (e: Exception) {
            isCapturing.set(false)
            onComplete(null)
        }
    }

    private fun tryFinalizeRawDng() {
        val img = pendingRawImage ?: return
        val res = pendingRawResult ?: return
        val chars = currentCharacteristics ?: return
        pendingRawImage = null
        pendingRawResult = null
        val cb = rawCaptureCallback
        rawCaptureCallback = null

        val saved = try {
            mediaStoreRepository.saveRawDng(
                characteristics = chars,
                captureResult = res,
                rawImage = img,
                orientationDegrees = getSensorDisplayRotation()
            )
        } finally {
            img.close()
        }
        isCapturing.set(false)
        cb?.invoke(saved)
    }

    private fun getSensorDisplayRotation(): Int {
        val chars = currentCharacteristics ?: return 0
        return chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    }

    private fun choosePreviewSize(sizes: Array<Size>?, resolution: VideoResolution): Size {
        if (sizes == null || sizes.isEmpty()) return Size(resolution.width, resolution.height)
        return sizes.firstOrNull { it.width == resolution.width && it.height == resolution.height }
            ?: sizes.minByOrNull { abs(it.width - resolution.width) + abs(it.height - resolution.height) }
            ?: Size(1920, 1080)
    }

    private fun kelvinToRggbGains(kelvin: Int): RggbChannelVector {
        // Tanner Helland / CIE daylight approximation normalized around 5500K
        val temp = (kelvin.coerceIn(2300, 9500)) / 100.0
        val r = if (temp <= 66.0) 1.0 else (1.292936 * (temp - 60.0).pow(-0.1332)).coerceIn(0.6, 2.2)
        val g = if (temp <= 66.0) {
            (0.39008 * ln(temp) - 0.63184).coerceIn(0.6, 1.4)
        } else {
            (1.12989 * (temp - 60.0).pow(-0.0755)).coerceIn(0.6, 1.4)
        }
        val b = when {
            temp >= 66.0 -> 1.0
            temp <= 19.0 -> 0.5
            else -> (0.5432 * ln(temp - 10.0) - 1.1962).coerceIn(0.5, 2.2)
        }
        // Invert white point into RGB channel gains normalized to G=1.0
        val redGain = (1.0 / r * g * 1.8).toFloat().coerceIn(0.8f, 3.2f)
        val blueGain = (1.0 / b * g * 1.8).toFloat().coerceIn(0.8f, 3.2f)
        return RggbChannelVector(redGain, 1.0f, 1.0f, blueGain)
    }

    fun closeSessionsAndDevices() {
        runCatching { primarySession?.close() }
        runCatching { primaryDevice?.close() }
        runCatching { secondarySession?.close() }
        runCatching { secondaryDevice?.close() }
        primarySession = null
        primaryDevice = null
        secondarySession = null
        secondaryDevice = null
        primaryPreviewSurface?.release()
        primaryPreviewSurface = null
        secondaryPreviewSurface?.release()
        secondaryPreviewSurface = null
        yuvBurstReader?.close()
        jpegHighResReader?.close()
        rawSensorReader?.close()
        yuvBurstReader = null
        jpegHighResReader = null
        rawSensorReader = null
    }

    fun release() {
        closeSessionsAndDevices()
        bgThread.quitSafely()
        sessionExecutor.shutdown()
    }
}
