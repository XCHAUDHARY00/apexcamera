package com.example.model

import android.net.Uri
import androidx.compose.runtime.Immutable

enum class CameraMode(val label: String) {
    CINEMATIC("CINEMATIC"),
    VIDEO("VIDEO"),
    PHOTO("PHOTO"),
    PORTRAIT("PORTRAIT"),
    PRO("PRO"),
    DUAL("DUAL")
}

enum class OpticalLens(val label: String, val zoomRatio: Float) {
    ULTRA_WIDE_0_6X("0.6x", 0.6f),
    MAIN_1X("1x", 1.0f),
    TELE_2X("2x", 2.0f),
    FRONT("Front", 1.0f)
}

enum class VideoResolution(
    val width: Int,
    val height: Int,
    val label: String,
    val bitrateBps: Int
) {
    HD_720P(1280, 720, "720p", 16_000_000),
    FHD_1080P(1920, 1080, "1080p", 28_000_000),
    UHD_4K(3840, 2160, "4K", 60_000_000)
}

enum class PhotographicStyle(
    val id: Int,
    val label: String,
    val defaultContrast: Float,
    val defaultWarmth: Float,
    val defaultVibrance: Float,
    val defaultExposureLift: Float
) {
    STANDARD(0, "Standard", 1.18f, 0.00f, 1.25f, 0.06f),
    RICH_CONTRAST(1, "Rich Contrast", 1.30f, -0.02f, 1.28f, 0.03f),
    VIBRANT(2, "Vibrant", 1.20f, 0.02f, 1.48f, 0.08f),
    WARM_GOLDEN(3, "Warm Golden", 1.20f, 0.24f, 1.26f, 0.07f),
    PSEUDO_LOG(4, "Pseudo-Log", 1.00f, 0.00f, 1.00f, 0.00f)
}

enum class PhotoCaptureFormat(val label: String) {
    SMART_HDR("Smart HDR"),
    HIGH_RES_50MP("50MP"),
    PRORAW_DNG("ProRAW")
}

enum class DualCamLayout(val label: String) {
    PIP("PiP"),
    SPLIT_VIEW("Split")
}

enum class FlashMode(val label: String) {
    OFF("OFF"),
    AUTO("AUTO"),
    ON("ON")
}

@Immutable
data class ColorGradingParams(
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val contrast: Float = PhotographicStyle.STANDARD.defaultContrast,
    val warmth: Float = PhotographicStyle.STANDARD.defaultWarmth,
    val vibrance: Float = PhotographicStyle.STANDARD.defaultVibrance,
    val exposureLift: Float = PhotographicStyle.STANDARD.defaultExposureLift,
    val clarity: Float = 0.35f,
    val focusPeakingEnabled: Boolean = false
)

@Immutable
data class ProManualParams(
    val isAutoExposure: Boolean = true,
    val iso: Int = 200,
    val shutterSpeedNs: Long = 16_666_667L, // 1/60s
    val isAutoFocus: Boolean = true,
    val manualFocusRatio: Float = 0.2f, // 0 = infinity, 1 = macro
    val isAutoWhiteBalance: Boolean = true,
    val kelvinWb: Int = 5500,
    val evSteps: Int = 0 // -6..+6 steps (1/3 EV each)
)

@Immutable
data class HardwareCapabilityReport(
    val rearMainId: String = "0",
    val rearUltraWideId: String? = null,
    val frontId: String? = null,
    val hardwareLevelLabel: String = "LEVEL_3",
    val supportsRaw: Boolean = false,
    val supportsOis: Boolean = false,
    val supportsConcurrentDualCam: Boolean = false,
    val maxPhotoMp: Int = 50,
    val supportedFpsOptions: List<Int> = listOf(24, 30, 48, 60),
    val isoRange: IntRange = 100..16000,
    val exposureTimeRangeNs: LongRange = 100_000L..32_000_000_000L,
    val minimumFocusDistance: Float = 10.0f,
    val focalLengthMm: Float = 5.4f,
    val apertureF: Float = 1.88f
)

@Immutable
data class HistogramData(
    val redBins: List<Float> = List(32) { 0f },
    val greenBins: List<Float> = List(32) { 0f },
    val blueBins: List<Float> = List(32) { 0f }
)

@Immutable
data class CapturedMediaInfo(
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val isRawDng: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

@Immutable
data class FocusReticleState(
    val normalizedX: Float = 0.5f,
    val normalizedY: Float = 0.5f,
    val isVisible: Boolean = false,
    val isLocked: Boolean = false,
    val evTrim: Float = 0f,
    val triggerId: Long = 0L
)
