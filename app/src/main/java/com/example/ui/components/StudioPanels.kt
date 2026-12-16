package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.ShutterSpeed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ColorGradingParams
import com.example.model.HardwareCapabilityReport
import com.example.model.HistogramData
import com.example.model.PhotoCaptureFormat
import com.example.model.PhotographicStyle
import com.example.model.ProManualParams
import com.example.model.VideoResolution
import com.example.ui.theme.AmberPro
import com.example.ui.theme.AmberWarm
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.FocusCyan
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.OledBlack
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.StudioHairline
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceElevated
import com.example.ui.theme.TitaniumSecondary
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun PhotographicStylesTray(
    grading: ColorGradingParams,
    onSelectStyle: (PhotographicStyle) -> Unit,
    onUpdateGrading: ((ColorGradingParams) -> ColorGradingParams) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = StudioSurface.copy(alpha = 0.94f),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "APPLE COLOR ENGINE · PHOTOGRAPHIC STYLES",
                style = MaterialTheme.typography.labelMedium,
                color = TitaniumSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PhotographicStyle.entries.forEach { style ->
                    val selected = grading.style == style
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) AmberPro else StudioSurfaceElevated)
                            .border(
                                width = 1.dp,
                                color = if (selected) AmberPro else StudioHairline,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { onSelectStyle(style) }
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .testTag("style_chip_${style.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = style.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) OledBlack else IvoryPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            StudioSliderRow(
                label = "TONE",
                valueText = String.format(Locale.US, "%.2f", grading.contrast),
                value = grading.contrast,
                valueRange = 0.95f..1.45f,
                onValueChange = { v -> onUpdateGrading { it.copy(contrast = v) } }
            )
            StudioSliderRow(
                label = "WARMTH",
                valueText = String.format(Locale.US, "%+.2f", grading.warmth),
                value = grading.warmth,
                valueRange = -0.45f..0.45f,
                onValueChange = { v -> onUpdateGrading { it.copy(warmth = v) } }
            )
            StudioSliderRow(
                label = "VIBRANCE",
                valueText = String.format(Locale.US, "%.2f", grading.vibrance),
                value = grading.vibrance,
                valueRange = 0.85f..1.65f,
                onValueChange = { v -> onUpdateGrading { it.copy(vibrance = v) } }
            )
            StudioSliderRow(
                label = "HDR LIFT",
                valueText = String.format(Locale.US, "%+.2f", grading.exposureLift),
                value = grading.exposureLift,
                valueRange = -0.05f..0.18f,
                onValueChange = { v -> onUpdateGrading { it.copy(exposureLift = v) } }
            )
        }
    }
}

@Composable
fun CinematicControlsTray(
    resolution: VideoResolution,
    fps: Int,
    supportedFps: List<Int>,
    shutter180Lock: Boolean,
    apertureF: Float,
    showApertureSlider: Boolean,
    onSelectResolution: (VideoResolution) -> Unit,
    onSelectFps: (Int) -> Unit,
    onToggleShutter180: () -> Unit,
    onChangeAperture: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = StudioSurface.copy(alpha = 0.94f),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "CINEMATIC VIDEO ENGINE",
                    style = MaterialTheme.typography.labelMedium,
                    color = TitaniumSecondary
                )
                Text(
                    text = "${resolution.bitrateBps / 1_000_000} Mbps HEVC",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPro
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Resolution segmented pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VideoResolution.entries.forEach { res ->
                    val selected = resolution == res
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) AmberPro else StudioSurfaceElevated)
                            .border(1.dp, if (selected) AmberPro else StudioHairline, RoundedCornerShape(12.dp))
                            .clickable { onSelectResolution(res) }
                            .padding(vertical = 10.dp)
                            .testTag("resolution_${res.label}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = res.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) OledBlack else IvoryPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Interactive FPS slider snapped to 24, 30, 48, 60
            val fpsSteps = listOf(24, 30, 48, 60)
            val currentIdx = fpsSteps.indexOf(fps).coerceAtLeast(0).toFloat()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "FPS",
                    style = MaterialTheme.typography.labelSmall,
                    color = TitaniumSecondary,
                    modifier = Modifier.width(64.dp)
                )
                Slider(
                    value = currentIdx,
                    onValueChange = { idx ->
                        val snapped = fpsSteps[idx.roundToInt().coerceIn(0, 3)]
                        onSelectFps(snapped)
                    },
                    valueRange = 0f..3f,
                    steps = 2,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("fps_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = AmberPro,
                        activeTrackColor = AmberPro,
                        inactiveTrackColor = StudioSurfaceElevated
                    )
                )
                val availTag = if (supportedFps.contains(fps)) "${fps}fps" else "${fps}fps*"
                Text(
                    text = availTag,
                    style = MaterialTheme.typography.labelSmall,
                    color = IvoryPrimary,
                    modifier = Modifier.width(56.dp)
                )
            }

            // 180° Shutter Rule Lock
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.ShutterSpeed,
                        contentDescription = null,
                        tint = if (shutter180Lock) AmberPro else TitaniumSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "180° Shutter Rule Lock",
                            style = MaterialTheme.typography.bodyMedium,
                            color = IvoryPrimary
                        )
                        Text(
                            text = if (shutter180Lock) "Locked 1/${fps * 2}s motion blur" else "Auto shutter",
                            style = MaterialTheme.typography.labelSmall,
                            color = TitaniumSecondary
                        )
                    }
                }
                Switch(
                    checked = shutter180Lock,
                    onCheckedChange = { onToggleShutter180() },
                    modifier = Modifier.testTag("shutter_180_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = OledBlack,
                        checkedTrackColor = AmberPro
                    )
                )
            }

            if (showApertureSlider && resolution != VideoResolution.UHD_4K) {
                Spacer(modifier = Modifier.height(6.dp))
                StudioSliderRow(
                    label = "BOKEH",
                    valueText = String.format(Locale.US, "f/%.1f", apertureF),
                    value = apertureF,
                    valueRange = 1.4f..16.0f,
                    onValueChange = onChangeAperture
                )
            }
        }
    }
}

@Composable
fun ProManualStudioTray(
    photoFormat: PhotoCaptureFormat,
    proParams: ProManualParams,
    focusPeaking: Boolean,
    capabilities: HardwareCapabilityReport,
    onSelectFormat: (PhotoCaptureFormat) -> Unit,
    onUpdatePro: ((ProManualParams) -> ProManualParams) -> Unit,
    onToggleFocusPeaking: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = StudioSurface.copy(alpha = 0.94f),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PhotoCaptureFormat.entries.forEach { fmt ->
                    val selected = photoFormat == fmt
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) AmberPro else StudioSurfaceElevated)
                            .border(1.dp, if (selected) AmberPro else StudioHairline, RoundedCornerShape(10.dp))
                            .clickable { onSelectFormat(fmt) }
                            .padding(vertical = 8.dp)
                            .testTag("format_${fmt.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = fmt.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) OledBlack else IvoryPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Manual Exposure (ISO + Shutter) toggle & sliders
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (proParams.isAutoExposure) "AE: AUTO" else "AE: MANUAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (proParams.isAutoExposure) TitaniumSecondary else AmberPro
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(StudioSurfaceElevated)
                        .clickable { onUpdatePro { it.copy(isAutoExposure = !it.isAutoExposure) } }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("pro_ae_toggle")
                ) {
                    Text(
                        text = if (proParams.isAutoExposure) "Unlock Manual" else "Reset Auto",
                        style = MaterialTheme.typography.labelSmall,
                        color = IvoryPrimary
                    )
                }
            }

            if (!proParams.isAutoExposure) {
                StudioSliderRow(
                    label = "ISO",
                    valueText = "${proParams.iso}",
                    value = proParams.iso.toFloat(),
                    valueRange = capabilities.isoRange.first.toFloat()..capabilities.isoRange.last.coerceAtMost(16000).toFloat(),
                    onValueChange = { v -> onUpdatePro { it.copy(iso = (v / 50f).roundToInt() * 50) } }
                )
                // Shutter speed log-mapped 1/4000s .. 1s
                val shutterLabel = formatShutterNs(proParams.shutterSpeedNs)
                StudioSliderRow(
                    label = "SHUTTER",
                    valueText = shutterLabel,
                    value = shutterNsToSlider(proParams.shutterSpeedNs),
                    valueRange = 0f..1f,
                    onValueChange = { t -> onUpdatePro { it.copy(shutterSpeedNs = sliderToShutterNs(t)) } }
                )
            }

            // Manual Focus + Focus Peaking
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (!proParams.isAutoFocus) AmberPro else StudioSurfaceElevated)
                        .clickable { onUpdatePro { it.copy(isAutoFocus = !it.isAutoFocus) } }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("pro_mf_toggle")
                ) {
                    Text(
                        text = if (proParams.isAutoFocus) "AF: Continuous" else "MF: Manual",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!proParams.isAutoFocus) OledBlack else IvoryPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (focusPeaking) FocusCyan else StudioSurfaceElevated)
                        .clickable { onToggleFocusPeaking() }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("focus_peaking_toggle")
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CenterFocusStrong,
                            contentDescription = null,
                            tint = if (focusPeaking) OledBlack else FocusCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "PEAKING",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (focusPeaking) OledBlack else IvoryPrimary
                        )
                    }
                }
            }

            if (!proParams.isAutoFocus) {
                StudioSliderRow(
                    label = "FOCUS",
                    valueText = if (proParams.manualFocusRatio < 0.1f) "INF" else String.format(Locale.US, "%.0f%%", proParams.manualFocusRatio * 100f),
                    value = proParams.manualFocusRatio,
                    valueRange = 0f..1f,
                    onValueChange = { v -> onUpdatePro { it.copy(manualFocusRatio = v) } }
                )
            }

            // Kelvin WB
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (proParams.isAutoWhiteBalance) "WB: AUTO" else "WB: ${proParams.kelvinWb}K",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (proParams.isAutoWhiteBalance) TitaniumSecondary else AmberPro
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(StudioSurfaceElevated)
                        .clickable { onUpdatePro { it.copy(isAutoWhiteBalance = !it.isAutoWhiteBalance) } }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("pro_wb_toggle")
                ) {
                    Text(
                        text = if (proParams.isAutoWhiteBalance) "Set Kelvin" else "Auto WB",
                        style = MaterialTheme.typography.labelSmall,
                        color = IvoryPrimary
                    )
                }
            }

            if (!proParams.isAutoWhiteBalance) {
                StudioSliderRow(
                    label = "KELVIN",
                    valueText = "${proParams.kelvinWb}K",
                    value = proParams.kelvinWb.toFloat(),
                    valueRange = 2300f..9500f,
                    onValueChange = { k -> onUpdatePro { it.copy(kelvinWb = (k / 100f).roundToInt() * 100) } }
                )
            }
        }
    }
}

@Composable
fun LiveRgbHistogramCard(
    histogram: HistogramData,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = OledBlack.copy(alpha = 0.68f),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = AmberPro,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "RGB HISTOGRAM",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    color = TitaniumSecondary
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Canvas(
                modifier = Modifier
                    .width(128.dp)
                    .height(42.dp)
            ) {
                val bins = histogram.redBins.size.coerceAtLeast(2)
                val stepX = size.width / (bins - 1).toFloat()

                fun drawChannel(values: List<Float>, color: Color) {
                    val path = Path()
                    values.forEachIndexed { idx, v ->
                        val x = idx * stepX
                        val y = size.height - (v.coerceIn(0f, 1f) * size.height)
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path = path, color = color, style = Stroke(width = 2.2f))
                }

                drawChannel(histogram.redBins, Color(0xFFFF453A).copy(alpha = 0.85f))
                drawChannel(histogram.greenBins, Color(0xFF32D74B).copy(alpha = 0.85f))
                drawChannel(histogram.blueBins, Color(0xFF0A84FF).copy(alpha = 0.85f))
            }
        }
    }
}

@Composable
fun HardwareDiagnosticsSheet(
    capabilities: HardwareCapabilityReport,
    gpuFrameTimeMs: Float,
    isMediaPipeGpuActive: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = RoundedCornerShape(24.dp),
        color = StudioSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Hardware & GPU Pipeline",
                    style = MaterialTheme.typography.titleMedium,
                    color = IvoryPrimary
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_diagnostics_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close hardware diagnostics",
                        tint = IvoryPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            HorizontalDivider(color = StudioHairline, modifier = Modifier.padding(vertical = 8.dp))

            DiagnosticRow("Camera2 Hardware Level", capabilities.hardwareLevelLabel, EmeraldLive)
            DiagnosticRow("Rear Main / Ultra-Wide IDs", "${capabilities.rearMainId} / ${capabilities.rearUltraWideId ?: "Logical"}", IvoryPrimary)
            DiagnosticRow("12-bit ProRAW (DNG)", if (capabilities.supportsRaw) "Supported" else "Smart HDR Fallback", if (capabilities.supportsRaw) EmeraldLive else AmberWarm)
            DiagnosticRow("Optical Stabilization (OIS)", if (capabilities.supportsOis) "Hardware Active" else "EIS Active", EmeraldLive)
            DiagnosticRow("Concurrent Dual-Cam", if (capabilities.supportsConcurrentDualCam) "Supported" else "Single-Stream Mode", if (capabilities.supportsConcurrentDualCam) EmeraldLive else TitaniumSecondary)
            DiagnosticRow("MediaPipe AI Depth", if (isMediaPipeGpuActive) "GPU Delegate" else "CPU / Saliency", FocusCyan)
            DiagnosticRow("OpenGL ES 3.0 Frame Time", String.format(Locale.US, "%.1f ms", gpuFrameTimeMs), if (gpuFrameTimeMs > 41f) RecordCrimson else EmeraldLive)
            DiagnosticRow("Max Sensor Resolution", "${capabilities.maxPhotoMp} MP · f/${capabilities.apertureF}", IvoryPrimary)
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = TitaniumSecondary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = valueColor,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = value, style = MaterialTheme.typography.labelSmall, color = valueColor)
        }
    }
}

@Composable
private fun StudioSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TitaniumSecondary,
            modifier = Modifier.width(68.dp)
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = AmberPro,
                activeTrackColor = AmberPro,
                inactiveTrackColor = StudioSurfaceElevated
            )
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelSmall,
            color = IvoryPrimary,
            modifier = Modifier.width(58.dp)
        )
    }
}

fun formatShutterNs(ns: Long): String {
    val sec = ns / 1_000_000_000.0
    return if (sec >= 0.8) {
        String.format(Locale.US, "%.1fs", sec)
    } else {
        val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
        "1/${denom}s"
    }
}

private fun shutterNsToSlider(ns: Long): Float {
    // Map 250us (1/4000s) .. 1s logarithmically to 0..1
    val minNs = 250_000.0
    val maxNs = 1_000_000_000.0
    val clamped = ns.toDouble().coerceIn(minNs, maxNs)
    return (kotlin.math.ln(clamped / minNs) / kotlin.math.ln(maxNs / minNs)).toFloat()
}

private fun sliderToShutterNs(t: Float): Long {
    val minNs = 250_000.0
    val maxNs = 1_000_000_000.0
    return (minNs * Math.pow(maxNs / minNs, t.toDouble().coerceIn(0.0, 1.0))).toLong()
}
