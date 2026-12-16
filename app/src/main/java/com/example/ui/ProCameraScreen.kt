package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.CameraMode
import com.example.model.DualCamLayout
import com.example.model.FlashMode
import com.example.model.FocusReticleState
import com.example.model.OpticalLens
import com.example.model.VideoResolution
import com.example.ui.components.CinematicControlsTray
import com.example.ui.components.HardwareDiagnosticsSheet
import com.example.ui.components.LiveRgbHistogramCard
import com.example.ui.components.PhotographicStylesTray
import com.example.ui.components.ProManualStudioTray
import com.example.ui.components.formatShutterNs
import com.example.ui.theme.AmberPro
import com.example.ui.theme.AmberWarm
import com.example.ui.theme.FocusCyan
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.OledBlack
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.StudioHairline
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceElevated
import com.example.ui.theme.TitaniumSecondary
import com.example.viewmodel.CameraUiState
import com.example.viewmodel.CameraViewModel
import com.example.viewmodel.StudioDrawer
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ProCameraScreen(viewModel: CameraViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var hasRequestedOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val camOk = results[Manifest.permission.CAMERA] == true
        viewModel.onPermissionsChanged(camOk)
    }

    // Zero-permission Android Photo Picker fallback when user taps gallery without recent capture
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
    }

    LaunchedEffect(Unit) {
        val camGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionsChanged(camGranted)
        if (!camGranted && !hasRequestedOnce) {
            hasRequestedOnce = true
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    var glSurfaceViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    DisposableEffect(lifecycleOwner, glSurfaceViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    glSurfaceViewRef?.onResume()
                    viewModel.onLifecycleResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.onLifecyclePause()
                    glSurfaceViewRef?.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Handle system back when a studio drawer is open
    BackHandler(enabled = uiState.activeDrawer != StudioDrawer.NONE) {
        viewModel.toggleDrawer(StudioDrawer.NONE)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
    ) {
        if (!uiState.permissionsGranted) {
            CameraPermissionGate(
                onRequestPermissions = {
                    permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                },
                onOpenSettings = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(intent)
                }
            )
            return@Box
        }

        // Full-bleed OpenGL ES 3.0 Viewfinder
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(uiState.cameraMode) {
                    detectTapGestures(
                        onTap = { offset ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            viewModel.onTapToFocus(nx, ny, rackBackground = false)
                        },
                        onDoubleTap = { offset ->
                            // Double-tap in Cinematic racks focus between foreground & background smoothly (0.6s)
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            viewModel.onTapToFocus(nx, ny, rackBackground = uiState.cameraMode == CameraMode.CINEMATIC)
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (uiState.focusReticle.isVisible) {
                            val delta = -dragAmount / 240f
                            viewModel.onEvTrimDrag(uiState.focusReticle.evTrim + delta)
                        }
                    }
                }
        ) {
            val viewportWidthPx = constraints.maxWidth
            val viewportHeightPx = constraints.maxHeight

            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        preserveEGLContextOnPause = true
                        setRenderer(viewModel.glRenderer)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        glSurfaceViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Precision Rule-of-Thirds Grid
            if (uiState.showGrid) {
                RuleOfThirdsGrid(modifier = Modifier.fillMaxSize())
            }

            // Tap-to-Track Rack Focus Reticle
            if (uiState.focusReticle.isVisible) {
                FocusReticleOverlay(
                    reticle = uiState.focusReticle,
                    widthPx = viewportWidthPx,
                    heightPx = viewportHeightPx,
                    isCinematic = uiState.cameraMode == CameraMode.CINEMATIC
                )
            }
        }

        // Top HUD Chrome (Safe Status Bar Padding)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .align(Alignment.TopCenter),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            TopStudioBar(
                uiState = uiState,
                onCycleFlash = viewModel::cycleFlashMode,
                onToggleGrid = viewModel::toggleGrid,
                onToggleStyles = { viewModel.toggleDrawer(StudioDrawer.STYLES) },
                onToggleCinematicDrawer = { viewModel.toggleDrawer(StudioDrawer.CINEMATIC_CONTROLS) },
                onToggleDiagnostics = { viewModel.toggleDrawer(StudioDrawer.HARDWARE_DIAGNOSTICS) }
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Recording Timer Badge
            AnimatedVisibility(visible = uiState.isRecording) {
                RecordingTimerPill(
                    elapsedSec = uiState.recordingElapsedSec,
                    resolution = uiState.videoResolution,
                    fps = uiState.targetFps
                )
            }

            // 4K Bokeh Thermal Guard Badge
            if (uiState.cameraMode == CameraMode.CINEMATIC && uiState.videoResolution == VideoResolution.UHD_4K) {
                StatusPill(
                    text = stringResource(R.string.thermal_guard_4k),
                    accentColor = AmberWarm,
                    onClick = { viewModel.toggleDrawer(StudioDrawer.CINEMATIC_CONTROLS) }
                )
            }

            // Live Thermal / Frame-Drop Guard One-Tap Pill (>41ms in 1080p Cinematic)
            if (uiState.showThermalDropPill && uiState.cameraMode == CameraMode.CINEMATIC) {
                Spacer(modifier = Modifier.height(6.dp))
                StatusPill(
                    text = stringResource(R.string.frame_drop_pill),
                    accentColor = RecordCrimson,
                    onClick = viewModel::switchTo720p60Cinematic,
                    modifier = Modifier.testTag("thermal_switch_720p_pill")
                )
            }

            // Transient Status Toast Banner
            AnimatedVisibility(visible = uiState.statusBanner != null) {
                uiState.statusBanner?.let { msg ->
                    Spacer(modifier = Modifier.height(6.dp))
                    StatusPill(text = msg, accentColor = FocusCyan, onClick = {})
                }
            }

            // Live RGB Histogram + Manual Telemetry Strip in PRO Mode
            if (uiState.cameraMode == CameraMode.PRO) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    TelemetryBadgeStrip(uiState)
                    LiveRgbHistogramCard(histogram = uiState.histogramData)
                }
            }
        }

        // Bottom Studio Deck (Navigation Bar Safe Padding)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(OledBlack.copy(alpha = 0.72f))
                .navigationBarsPadding()
                .padding(bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Expandable Studio Control Trays
            AnimatedVisibility(
                visible = uiState.activeDrawer == StudioDrawer.STYLES,
                enter = slideInVertically { it / 2 } + fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = slideOutVertically { it / 2 } + fadeOut()
            ) {
                PhotographicStylesTray(
                    grading = uiState.colorGrading,
                    onSelectStyle = viewModel::selectPhotographicStyle,
                    onUpdateGrading = viewModel::updateColorGrading,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            AnimatedVisibility(
                visible = uiState.activeDrawer == StudioDrawer.CINEMATIC_CONTROLS,
                enter = slideInVertically { it / 2 } + fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = slideOutVertically { it / 2 } + fadeOut()
            ) {
                CinematicControlsTray(
                    resolution = uiState.videoResolution,
                    fps = uiState.targetFps,
                    supportedFps = uiState.capabilities.supportedFpsOptions,
                    shutter180Lock = uiState.shutter180Lock,
                    apertureF = uiState.apertureF,
                    showApertureSlider = uiState.cameraMode == CameraMode.CINEMATIC || uiState.cameraMode == CameraMode.PORTRAIT,
                    onSelectResolution = viewModel::setVideoResolution,
                    onSelectFps = viewModel::setTargetFps,
                    onToggleShutter180 = viewModel::toggleShutter180Lock,
                    onChangeAperture = viewModel::setAperture,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            AnimatedVisibility(
                visible = uiState.activeDrawer == StudioDrawer.PRO_MANUAL,
                enter = slideInVertically { it / 2 } + fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = slideOutVertically { it / 2 } + fadeOut()
            ) {
                ProManualStudioTray(
                    photoFormat = uiState.photoFormat,
                    proParams = uiState.proParams,
                    focusPeaking = uiState.colorGrading.focusPeakingEnabled,
                    capabilities = uiState.capabilities,
                    onSelectFormat = viewModel::selectPhotoFormat,
                    onUpdatePro = viewModel::updateProManual,
                    onToggleFocusPeaking = {
                        viewModel.updateColorGrading { it.copy(focusPeakingEnabled = !it.focusPeakingEnabled) }
                    },
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            // Quick contextual pill row (Dual-Cam layout, Aperture quick pill, Pro Studio drawer)
            ContextualQuickActionsRow(
                uiState = uiState,
                onToggleDualLayout = viewModel::toggleDualCamLayout,
                onToggleProDrawer = { viewModel.toggleDrawer(StudioDrawer.PRO_MANUAL) },
                onToggleCinematicDrawer = { viewModel.toggleDrawer(StudioDrawer.CINEMATIC_CONTROLS) }
            )

            // Physical Optical Lens Selector (0.6x / 1x / 2x / Front)
            LensSelectorRow(
                activeLens = uiState.activeLens,
                isDualMode = uiState.cameraMode == CameraMode.DUAL,
                onSelectLens = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.selectLens(it)
                }
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Mode Carousel (CINEMATIC / VIDEO / PHOTO / PORTRAIT / PRO / DUAL)
            ModeCarouselRow(
                activeMode = uiState.cameraMode,
                onSelectMode = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.selectMode(it)
                }
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Shutter Row (Gallery Thumbnail | Pro Shutter | Flip Camera)
            ShutterControlRow(
                uiState = uiState,
                onOpenGallery = {
                    val last = uiState.lastCapturedMedia
                    if (last != null) {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, last.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            )
                        }.onFailure {
                            photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }
                    } else {
                        photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }
                },
                onShutterClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.onShutterPressed()
                },
                onFlipCamera = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.flipFrontRear()
                }
            )
        }

        // Hardware Diagnostics Overlay
        if (uiState.activeDrawer == StudioDrawer.HARDWARE_DIAGNOSTICS) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(OledBlack.copy(alpha = 0.65f))
                    .clickable { viewModel.toggleDrawer(StudioDrawer.NONE) },
                contentAlignment = Alignment.Center
            ) {
                HardwareDiagnosticsSheet(
                    capabilities = uiState.capabilities,
                    gpuFrameTimeMs = uiState.gpuFrameTimeMs,
                    isMediaPipeGpuActive = uiState.isMediaPipeGpuActive,
                    onDismiss = { viewModel.toggleDrawer(StudioDrawer.NONE) },
                    modifier = Modifier.clickable(enabled = false) {}
                )
            }
        }
    }
}

@Composable
private fun TopStudioBar(
    uiState: CameraUiState,
    onCycleFlash: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleStyles: () -> Unit,
    onToggleCinematicDrawer: () -> Unit,
    onToggleDiagnostics: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(OledBlack.copy(alpha = 0.52f))
            .border(1.dp, StudioHairline.copy(alpha = 0.7f), RoundedCornerShape(24.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onCycleFlash,
            modifier = Modifier.testTag("flash_button")
        ) {
            Icon(
                imageVector = when (uiState.flashMode) {
                    FlashMode.OFF -> Icons.Default.FlashOff
                    FlashMode.AUTO -> Icons.Default.FlashAuto
                    FlashMode.ON -> Icons.Default.FlashOn
                },
                contentDescription = stringResource(R.string.flash_toggle_desc),
                tint = if (uiState.flashMode == FlashMode.ON) AmberPro else IvoryPrimary,
                modifier = Modifier.size(20.dp)
            )
        }

        IconButton(
            onClick = onToggleGrid,
            modifier = Modifier.testTag("grid_button")
        ) {
            Icon(
                imageVector = Icons.Default.GridOn,
                contentDescription = stringResource(R.string.grid_toggle_desc),
                tint = if (uiState.showGrid) AmberPro else TitaniumSecondary,
                modifier = Modifier.size(20.dp)
            )
        }

        // Center Video / Color Badge
        val isVideoFamily = uiState.cameraMode == CameraMode.CINEMATIC ||
            uiState.cameraMode == CameraMode.VIDEO ||
            uiState.cameraMode == CameraMode.DUAL

        if (isVideoFamily) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(StudioSurfaceElevated)
                    .border(1.dp, StudioHairline, RoundedCornerShape(14.dp))
                    .clickable(onClick = onToggleCinematicDrawer)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("top_resolution_fps_pill")
            ) {
                Text(
                    text = "${uiState.videoResolution.label} · ${uiState.targetFps} FPS",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPro
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(StudioSurfaceElevated)
                    .border(1.dp, StudioHairline, RoundedCornerShape(14.dp))
                    .clickable(onClick = onToggleStyles)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("top_style_pill")
            ) {
                Text(
                    text = uiState.colorGrading.style.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPro
                )
            }
        }

        IconButton(
            onClick = onToggleStyles,
            modifier = Modifier.testTag("styles_button")
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = stringResource(R.string.styles_panel_desc),
                tint = if (uiState.activeDrawer == StudioDrawer.STYLES) AmberPro else IvoryPrimary,
                modifier = Modifier.size(20.dp)
            )
        }

        IconButton(
            onClick = onToggleDiagnostics,
            modifier = Modifier.testTag("hardware_info_button")
        ) {
            Icon(
                imageVector = Icons.Default.Memory,
                contentDescription = stringResource(R.string.hardware_info_desc),
                tint = if (uiState.activeDrawer == StudioDrawer.HARDWARE_DIAGNOSTICS) AmberPro else IvoryPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ContextualQuickActionsRow(
    uiState: CameraUiState,
    onToggleDualLayout: () -> Unit,
    onToggleProDrawer: () -> Unit,
    onToggleCinematicDrawer: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (uiState.cameraMode == CameraMode.CINEMATIC || uiState.cameraMode == CameraMode.PORTRAIT) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(StudioSurfaceElevated.copy(alpha = 0.85f))
                    .border(1.dp, StudioHairline, RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleCinematicDrawer)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("aperture_pill")
            ) {
                Text(
                    text = String.format(Locale.US, "f/%.1f", uiState.apertureF),
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPro
                )
            }
        } else if (uiState.cameraMode == CameraMode.PRO) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(StudioSurfaceElevated.copy(alpha = 0.85f))
                    .border(1.dp, StudioHairline, RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleProDrawer)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("pro_studio_pill")
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = AmberPro,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${uiState.photoFormat.label} · Studio Controls",
                        style = MaterialTheme.typography.labelSmall,
                        color = IvoryPrimary
                    )
                }
            }
        } else if (uiState.cameraMode == CameraMode.DUAL) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(StudioSurfaceElevated.copy(alpha = 0.85f))
                    .border(1.dp, StudioHairline, RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleDualLayout)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("dual_layout_pill")
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Splitscreen,
                        contentDescription = null,
                        tint = AmberPro,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Dual: ${uiState.dualCamLayout.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = IvoryPrimary
                    )
                }
            }
        } else if (uiState.cameraMode == CameraMode.VIDEO) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(StudioSurfaceElevated.copy(alpha = 0.85f))
                    .border(1.dp, StudioHairline, RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleCinematicDrawer)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("video_controls_pill")
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null,
                        tint = AmberPro,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${uiState.videoResolution.label} ${uiState.targetFps}fps · ${if (uiState.shutter180Lock) "180°" else "Auto"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = IvoryPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun LensSelectorRow(
    activeLens: OpticalLens,
    isDualMode: Boolean,
    onSelectLens: (OpticalLens) -> Unit
) {
    val lenses = if (isDualMode) {
        listOf(OpticalLens.ULTRA_WIDE_0_6X, OpticalLens.MAIN_1X, OpticalLens.TELE_2X)
    } else {
        OpticalLens.entries
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        lenses.forEach { lens ->
            val selected = activeLens == lens
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .background(if (selected) StudioSurfaceElevated else OledBlack.copy(alpha = 0.55f))
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) AmberPro else StudioHairline,
                        shape = CircleShape
                    )
                    .clickable { onSelectLens(lens) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("lens_${lens.name.lowercase()}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = lens.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) AmberPro else IvoryPrimary
                )
            }
        }
    }
}

@Composable
private fun ModeCarouselRow(
    activeMode: CameraMode,
    onSelectMode: (CameraMode) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CameraMode.entries.forEach { mode ->
            val selected = activeMode == mode
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag("mode_${mode.name.lowercase()}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) AmberPro else TitaniumSecondary
                )
            }
        }
    }
}

@Composable
private fun ShutterControlRow(
    uiState: CameraUiState,
    onOpenGallery: () -> Unit,
    onShutterClick: () -> Unit,
    onFlipCamera: () -> Unit
) {
    val isVideoMode = uiState.cameraMode == CameraMode.CINEMATIC ||
        uiState.cameraMode == CameraMode.VIDEO ||
        uiState.cameraMode == CameraMode.DUAL

    val innerCornerRadius by animateDpAsState(
        targetValue = if (uiState.isRecording) 8.dp else 30.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "shutterRadius"
    )
    val innerSize by animateDpAsState(
        targetValue = if (uiState.isRecording) 28.dp else 58.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "shutterSize"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Gallery / Latest Media Button
        Surface(
            onClick = onOpenGallery,
            modifier = Modifier
                .size(50.dp)
                .testTag("gallery_button"),
            shape = RoundedCornerShape(14.dp),
            color = StudioSurfaceElevated,
            border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = stringResource(R.string.gallery_thumb_desc),
                    tint = if (uiState.lastCapturedMedia != null) AmberPro else IvoryPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // Tactile Apple-Inspired Shutter / Record Button
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .border(3.dp, IvoryPrimary, CircleShape)
                .clickable(onClick = onShutterClick)
                .testTag("shutter_button"),
            contentAlignment = Alignment.Center
        ) {
            if (uiState.isCapturingPhoto) {
                CircularProgressIndicator(
                    modifier = Modifier.size(46.dp),
                    color = AmberPro,
                    strokeWidth = 3.dp
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(innerSize)
                        .clip(RoundedCornerShape(innerCornerRadius))
                        .background(if (isVideoMode) RecordCrimson else IvoryPrimary)
                )
            }
        }

        // Flip Front / Rear Camera Button
        Surface(
            onClick = onFlipCamera,
            modifier = Modifier
                .size(50.dp)
                .testTag("flip_camera_button"),
            shape = CircleShape,
            color = StudioSurfaceElevated,
            border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Cameraswitch,
                    contentDescription = stringResource(R.string.flip_camera_desc),
                    tint = IvoryPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun RuleOfThirdsGrid(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val lineColor = Color.White.copy(alpha = 0.22f)
        val stroke = 1.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(lineColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = stroke)
        drawLine(lineColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = stroke)
        drawLine(lineColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = stroke)
        drawLine(lineColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = stroke)
    }
}

@Composable
private fun FocusReticleOverlay(
    reticle: FocusReticleState,
    widthPx: Int,
    heightPx: Int,
    isCinematic: Boolean
) {
    val boxSizePx = 160
    val xPx = (reticle.normalizedX * widthPx - boxSizePx / 2f).roundToInt().coerceIn(0, (widthPx - boxSizePx).coerceAtLeast(0))
    val yPx = (reticle.normalizedY * heightPx - boxSizePx / 2f).roundToInt().coerceIn(0, (heightPx - boxSizePx).coerceAtLeast(0))

    Column(
        modifier = Modifier.offset { IntOffset(xPx, yPx) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(66.dp)
                .border(1.5.dp, AmberPro, RoundedCornerShape(8.dp))
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (isCinematic) "RACK FOCUS" else String.format(Locale.US, "EV %+.1f", reticle.evTrim),
            style = MaterialTheme.typography.labelSmall,
            fontSize = 9.sp,
            color = AmberPro,
            modifier = Modifier
                .background(OledBlack.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun RecordingTimerPill(
    elapsedSec: Int,
    resolution: VideoResolution,
    fps: Int
) {
    val mins = elapsedSec / 60
    val secs = elapsedSec % 60
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = RecordCrimson,
        modifier = Modifier.testTag("recording_timer_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Videocam,
                contentDescription = null,
                tint = IvoryPrimary,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = String.format(Locale.US, "%02d:%02d · %s %d", mins, secs, resolution.label, fps),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = IvoryPrimary
            )
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = OledBlack.copy(alpha = 0.78f),
        border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = IvoryPrimary
            )
        }
    }
}

@Composable
private fun TelemetryBadgeStrip(uiState: CameraUiState) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OledBlack.copy(alpha = 0.68f),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = "ISO ${uiState.proParams.iso}  ${formatShutterNs(uiState.proParams.shutterSpeedNs)}",
                style = MaterialTheme.typography.labelSmall,
                color = AmberPro
            )
            Text(
                text = "${uiState.capabilities.hardwareLevelLabel} · ${if (uiState.proParams.isAutoWhiteBalance) "AWB" else "${uiState.proParams.kelvinWb}K"}",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = TitaniumSecondary
            )
        }
    }
}

@Composable
private fun CameraPermissionGate(
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = StudioSurface,
            border = androidx.compose.foundation.BorderStroke(1.dp, StudioHairline)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(AmberPro.copy(alpha = 0.14f))
                        .border(1.dp, AmberPro.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = null,
                        tint = AmberPro,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.camera_permission_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = IvoryPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.camera_permission_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TitaniumSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(22.dp))
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("grant_camera_permission_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AmberPro, contentColor = OledBlack)
                ) {
                    Text(
                        text = stringResource(R.string.grant_access),
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_settings_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = stringResource(R.string.open_settings),
                        color = IvoryPrimary
                    )
                }
            }
        }
    }
}
