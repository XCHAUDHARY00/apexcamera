package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.SurfaceTexture
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.MediaPipeDepthEngine
import com.example.camera.Camera2HardwareController
import com.example.model.CameraMode
import com.example.model.CapturedMediaInfo
import com.example.model.ColorGradingParams
import com.example.model.DualCamLayout
import com.example.model.FlashMode
import com.example.model.FocusReticleState
import com.example.model.HardwareCapabilityReport
import com.example.model.HistogramData
import com.example.model.OpticalLens
import com.example.model.PhotoCaptureFormat
import com.example.model.PhotographicStyle
import com.example.model.ProManualParams
import com.example.model.VideoResolution
import com.example.render.CameraGLRenderer
import com.example.render.MertensFusionEngine
import com.example.storage.MediaStoreRepository
import com.example.video.HardwareVideoEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val Context.cameraPrefs by preferencesDataStore(name = "apexcam_prefs")

enum class StudioDrawer {
    NONE,
    STYLES,
    CINEMATIC_CONTROLS,
    PRO_MANUAL,
    HARDWARE_DIAGNOSTICS
}

data class CameraUiState(
    val permissionsGranted: Boolean = false,
    val cameraMode: CameraMode = CameraMode.PHOTO,
    val activeLens: OpticalLens = OpticalLens.MAIN_1X,
    val videoResolution: VideoResolution = VideoResolution.FHD_1080P,
    val targetFps: Int = 30,
    val shutter180Lock: Boolean = true,
    val apertureF: Float = 2.8f,
    val photoFormat: PhotoCaptureFormat = PhotoCaptureFormat.SMART_HDR,
    val dualCamLayout: DualCamLayout = DualCamLayout.PIP,
    val flashMode: FlashMode = FlashMode.AUTO,
    val colorGrading: ColorGradingParams = ColorGradingParams(),
    val proParams: ProManualParams = ProManualParams(),
    val capabilities: HardwareCapabilityReport = HardwareCapabilityReport(),
    val histogramData: HistogramData = HistogramData(),
    val focusReticle: FocusReticleState = FocusReticleState(),
    val isRecording: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val isCapturingPhoto: Boolean = false,
    val lastCapturedMedia: CapturedMediaInfo? = null,
    val gpuFrameTimeMs: Float = 8.4f,
    val showThermalDropPill: Boolean = false,
    val showGrid: Boolean = true,
    val activeDrawer: StudioDrawer = StudioDrawer.NONE,
    val statusBanner: String? = null,
    val isMediaPipeGpuActive: Boolean = false
)

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val mediaStoreRepo = MediaStoreRepository(application)
    private val depthEngine = MediaPipeDepthEngine(application)
    private val mertensEngine = MertensFusionEngine(application)
    private val videoEncoder = HardwareVideoEncoder(mediaStoreRepo)

    private val cameraController = Camera2HardwareController(
        context = application,
        mediaStoreRepository = mediaStoreRepo,
        mertensFusionEngine = mertensEngine,
        onCapabilitiesDetected = { report ->
            _uiState.update { it.copy(capabilities = report) }
        },
        onStatusMessage = { msg -> showBanner(msg) },
        onLiveTelemetry = { iso, shutterNs ->
            if (_uiState.value.proParams.isAutoExposure && (iso != null || shutterNs != null)) {
                _uiState.update { state ->
                    state.copy(
                        proParams = state.proParams.copy(
                            iso = iso ?: state.proParams.iso,
                            shutterSpeedNs = shutterNs ?: state.proParams.shutterSpeedNs
                        )
                    )
                }
            }
        }
    )

    val glRenderer = CameraGLRenderer(
        context = application,
        depthEngine = depthEngine,
        onSurfacesReady = { rear, front ->
            rearSurfaceTexture = rear
            frontSurfaceTexture = front
            viewModelScope.launch(Dispatchers.Main) {
                if (_uiState.value.permissionsGranted) {
                    openCameraPipeline()
                }
            }
        },
        onGpuFrameTimeMs = { ms ->
            _uiState.update {
                it.copy(
                    gpuFrameTimeMs = ms,
                    isMediaPipeGpuActive = depthEngine.isGpuDelegateActive
                )
            }
        },
        onThermalDropWarning = {
            _uiState.update { it.copy(showThermalDropPill = true) }
        },
        onHistogramUpdated = { hist ->
            _uiState.update { it.copy(histogramData = hist) }
        }
    )

    private var rearSurfaceTexture: SurfaceTexture? = null
    private var frontSurfaceTexture: SurfaceTexture? = null
    private var recordingTimerJob: Job? = null
    private var bannerJob: Job? = null
    private var focusHideJob: Job? = null

    private object PrefKeys {
        val STYLE_ID = intPreferencesKey("style_id")
        val SHOW_GRID = booleanPreferencesKey("show_grid")
        val SHUTTER_180 = booleanPreferencesKey("shutter_180")
    }

    init {
        cameraController.inspectHardwareCapabilities()
        viewModelScope.launch {
            val prefs = getApplication<Application>().cameraPrefs.data.first()
            val savedStyle = PhotographicStyle.entries.find { it.id == prefs[PrefKeys.STYLE_ID] }
                ?: PhotographicStyle.STANDARD
            val grid = prefs[PrefKeys.SHOW_GRID] ?: true
            val lock180 = prefs[PrefKeys.SHUTTER_180] ?: true
            _uiState.update { state ->
                val grading = state.colorGrading.copy(
                    style = savedStyle,
                    contrast = savedStyle.defaultContrast,
                    warmth = savedStyle.defaultWarmth,
                    vibrance = savedStyle.defaultVibrance,
                    exposureLift = savedStyle.defaultExposureLift
                )
                glRenderer.colorGrading = grading
                state.copy(colorGrading = grading, showGrid = grid, shutter180Lock = lock180)
            }
        }
    }

    fun onPermissionsChanged(granted: Boolean) {
        val wasGranted = _uiState.value.permissionsGranted
        _uiState.update { it.copy(permissionsGranted = granted) }
        if (granted && !wasGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        }
    }

    fun onLifecycleResume() {
        if (_uiState.value.permissionsGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        }
    }

    fun onLifecyclePause() {
        if (_uiState.value.isRecording) {
            stopVideoRecording()
        }
        cameraController.closeSessionsAndDevices()
    }

    private fun openCameraPipeline() {
        val rear = rearSurfaceTexture ?: return
        val s = _uiState.value
        cameraController.openCamera(
            primarySurfaceTexture = rear,
            secondarySurfaceTexture = frontSurfaceTexture,
            lens = s.activeLens,
            mode = s.cameraMode,
            resolution = s.videoResolution,
            fps = s.targetFps,
            shutter180 = s.shutter180Lock,
            photoFormat = s.photoFormat
        )
        syncRendererAndHardware()
    }

    fun selectMode(mode: CameraMode) {
        if (_uiState.value.isRecording) return
        val prevMode = _uiState.value.cameraMode
        _uiState.update { state ->
            val nextDrawer = when {
                mode == CameraMode.CINEMATIC && state.activeDrawer == StudioDrawer.PRO_MANUAL -> StudioDrawer.CINEMATIC_CONTROLS
                mode == CameraMode.PRO && state.activeDrawer == StudioDrawer.CINEMATIC_CONTROLS -> StudioDrawer.PRO_MANUAL
                else -> state.activeDrawer
            }
            val nextLens = if (mode == CameraMode.DUAL && state.activeLens == OpticalLens.FRONT) {
                OpticalLens.MAIN_1X
            } else {
                state.activeLens
            }
            state.copy(
                cameraMode = mode,
                activeLens = nextLens,
                activeDrawer = nextDrawer,
                showThermalDropPill = false
            )
        }
        val needsReopen = (prevMode == CameraMode.DUAL) != (mode == CameraMode.DUAL) ||
            isPhotoMode(prevMode) != isPhotoMode(mode)
        if (needsReopen && _uiState.value.permissionsGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        } else {
            syncRendererAndHardware()
        }
    }

    fun selectLens(lens: OpticalLens) {
        if (_uiState.value.isRecording || _uiState.value.activeLens == lens) return
        val prevLens = _uiState.value.activeLens
        _uiState.update { it.copy(activeLens = lens) }
        val physicalSwitch = (prevLens == OpticalLens.MAIN_1X && lens == OpticalLens.TELE_2X) ||
            (prevLens == OpticalLens.TELE_2X && lens == OpticalLens.MAIN_1X)
        if (physicalSwitch) {
            syncRendererAndHardware()
        } else if (_uiState.value.permissionsGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        }
    }

    fun flipFrontRear() {
        val next = if (_uiState.value.activeLens == OpticalLens.FRONT) {
            OpticalLens.MAIN_1X
        } else {
            OpticalLens.FRONT
        }
        selectLens(next)
    }

    fun setVideoResolution(resolution: VideoResolution) {
        if (_uiState.value.isRecording) return
        _uiState.update {
            it.copy(
                videoResolution = resolution,
                showThermalDropPill = false
            )
        }
        if (_uiState.value.permissionsGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        } else {
            syncRendererAndHardware()
        }
    }

    fun setTargetFps(fps: Int) {
        if (_uiState.value.isRecording) return
        _uiState.update { it.copy(targetFps = fps) }
        syncRendererAndHardware()
    }

    fun switchTo720p60Cinematic() {
        _uiState.update {
            it.copy(
                cameraMode = CameraMode.CINEMATIC,
                videoResolution = VideoResolution.HD_720P,
                targetFps = 60,
                showThermalDropPill = false
            )
        }
        if (_uiState.value.permissionsGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        }
        showBanner("Switched to 720p 60fps Cinematic for zero-drop bokeh")
    }

    fun toggleShutter180Lock() {
        val next = !_uiState.value.shutter180Lock
        _uiState.update { it.copy(shutter180Lock = next) }
        syncRendererAndHardware()
        viewModelScope.launch {
            getApplication<Application>().cameraPrefs.edit { it[PrefKeys.SHUTTER_180] = next }
        }
    }

    fun setAperture(aperture: Float) {
        val clamped = aperture.coerceIn(1.4f, 16.0f)
        _uiState.update { it.copy(apertureF = clamped) }
        glRenderer.apertureF = clamped
    }

    fun selectPhotoFormat(format: PhotoCaptureFormat) {
        val changed = _uiState.value.photoFormat != format
        _uiState.update { it.copy(photoFormat = format) }
        if (format == PhotoCaptureFormat.PRORAW_DNG && !_uiState.value.capabilities.supportsRaw) {
            showBanner("RAW_SENSOR unavailable on this sensor; Smart HDR fallback active")
        }
        if (changed && _uiState.value.permissionsGranted && rearSurfaceTexture != null) {
            openCameraPipeline()
        }
    }

    fun toggleDualCamLayout() {
        val next = if (_uiState.value.dualCamLayout == DualCamLayout.PIP) {
            DualCamLayout.SPLIT_VIEW
        } else {
            DualCamLayout.PIP
        }
        _uiState.update { it.copy(dualCamLayout = next) }
        glRenderer.dualCamLayout = next
    }

    fun cycleFlashMode() {
        val next = when (_uiState.value.flashMode) {
            FlashMode.OFF -> FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.ON
            FlashMode.ON -> FlashMode.OFF
        }
        _uiState.update { it.copy(flashMode = next) }
        syncRendererAndHardware()
    }

    fun toggleGrid() {
        val next = !_uiState.value.showGrid
        _uiState.update { it.copy(showGrid = next) }
        viewModelScope.launch {
            getApplication<Application>().cameraPrefs.edit { it[PrefKeys.SHOW_GRID] = next }
        }
    }

    fun toggleDrawer(drawer: StudioDrawer) {
        _uiState.update { state ->
            state.copy(activeDrawer = if (state.activeDrawer == drawer) StudioDrawer.NONE else drawer)
        }
    }

    fun selectPhotographicStyle(style: PhotographicStyle) {
        val updated = _uiState.value.colorGrading.copy(
            style = style,
            contrast = style.defaultContrast,
            warmth = style.defaultWarmth,
            vibrance = style.defaultVibrance,
            exposureLift = style.defaultExposureLift
        )
        _uiState.update { it.copy(colorGrading = updated) }
        glRenderer.colorGrading = updated
        viewModelScope.launch {
            getApplication<Application>().cameraPrefs.edit { it[PrefKeys.STYLE_ID] = style.id }
        }
    }

    fun updateColorGrading(transform: (ColorGradingParams) -> ColorGradingParams) {
        val updated = transform(_uiState.value.colorGrading)
        _uiState.update { it.copy(colorGrading = updated) }
        glRenderer.colorGrading = updated
    }

    fun updateProManual(transform: (ProManualParams) -> ProManualParams) {
        val updated = transform(_uiState.value.proParams)
        _uiState.update { it.copy(proParams = updated) }
        syncRendererAndHardware()
    }

    fun onTapToFocus(normX: Float, normY: Float, rackBackground: Boolean = false) {
        cameraController.triggerTapToFocus(normX, normY)
        glRenderer.triggerRackFocus(normX, normY, rackBackground)
        _uiState.update {
            it.copy(
                focusReticle = FocusReticleState(
                    normalizedX = normX,
                    normalizedY = normY,
                    isVisible = true,
                    isLocked = false,
                    evTrim = it.proParams.evSteps / 3f,
                    triggerId = System.currentTimeMillis()
                )
            )
        }
        focusHideJob?.cancel()
        focusHideJob = viewModelScope.launch {
            delay(2600)
            _uiState.update { it.copy(focusReticle = it.focusReticle.copy(isVisible = false)) }
        }
    }

    fun onEvTrimDrag(evFloat: Float) {
        val steps = (evFloat.coerceIn(-2f, 2f) * 3f).toInt().coerceIn(-6, 6)
        _uiState.update {
            it.copy(
                proParams = it.proParams.copy(evSteps = steps),
                focusReticle = it.focusReticle.copy(evTrim = steps / 3f)
            )
        }
        syncRendererAndHardware()
    }

    fun onShutterPressed() {
        val state = _uiState.value
        if (!state.permissionsGranted) return

        if (isPhotoMode(state.cameraMode)) {
            if (state.isCapturingPhoto) return
            _uiState.update { it.copy(isCapturingPhoto = true) }
            cameraController.capturePhoto(state.photoFormat, state.colorGrading) { saved ->
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        lastCapturedMedia = saved ?: it.lastCapturedMedia
                    )
                }
                if (saved != null) {
                    val tag = if (saved.isRawDng) "Saved 12-bit ProRAW DNG" else "Saved ${saved.displayName}"
                    showBanner(tag)
                } else {
                    showBanner("Capture failed — ensure Camera2 stream is active")
                }
            }
        } else {
            if (state.isRecording) {
                stopVideoRecording()
            } else {
                startVideoRecording()
            }
        }
    }

    private fun startVideoRecording() {
        val state = _uiState.value
        val res = if (state.cameraMode == CameraMode.DUAL && state.videoResolution == VideoResolution.UHD_4K) {
            VideoResolution.FHD_1080P
        } else {
            state.videoResolution
        }
        val surface = videoEncoder.startRecording(
            resolution = res,
            fps = state.targetFps,
            preferHevc = true,
            includeAudio = true
        )
        if (surface == null) {
            showBanner("Unable to initialize hardware video encoder")
            return
        }
        glRenderer.attachEncoderSurface(surface, videoEncoder.activeWidth, videoEncoder.activeHeight)
        _uiState.update { it.copy(isRecording = true, recordingElapsedSec = 0) }
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            while (true) {
                delay(1000)
                _uiState.update { it.copy(recordingElapsedSec = it.recordingElapsedSec + 1) }
            }
        }
    }

    private fun stopVideoRecording() {
        recordingTimerJob?.cancel()
        glRenderer.detachEncoderSurface()
        _uiState.update { it.copy(isRecording = false) }
        viewModelScope.launch(Dispatchers.IO) {
            val saved = videoEncoder.stopRecording()
            _uiState.update {
                it.copy(lastCapturedMedia = saved ?: it.lastCapturedMedia)
            }
            if (saved != null) {
                showBanner("Saved ${saved.displayName}")
            }
        }
    }

    private fun syncRendererAndHardware() {
        val s = _uiState.value
        glRenderer.cameraMode = s.cameraMode
        glRenderer.videoResolution = s.videoResolution
        glRenderer.colorGrading = s.colorGrading
        glRenderer.apertureF = s.apertureF
        glRenderer.dualCamLayout = s.dualCamLayout
        cameraController.updateSettings(
            mode = s.cameraMode,
            lens = s.activeLens,
            fps = s.targetFps,
            shutter180 = s.shutter180Lock,
            flashMode = s.flashMode,
            proParams = s.proParams,
            grading = s.colorGrading
        )
    }

    private fun isPhotoMode(mode: CameraMode): Boolean =
        mode == CameraMode.PHOTO || mode == CameraMode.PORTRAIT || mode == CameraMode.PRO

    private fun showBanner(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
        bannerJob?.cancel()
        bannerJob = viewModelScope.launch {
            delay(3200)
            _uiState.update { it.copy(statusBanner = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (_uiState.value.isRecording) {
            runCatching { videoEncoder.stopRecording() }
        }
        cameraController.release()
        glRenderer.release()
        depthEngine.close()
    }
}
