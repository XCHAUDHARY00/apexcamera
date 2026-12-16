package com.example.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.example.ai.DepthMaskFrame
import com.example.ai.MediaPipeDepthEngine
import com.example.model.CameraMode
import com.example.model.ColorGradingParams
import com.example.model.DualCamLayout
import com.example.model.HistogramData
import com.example.model.VideoResolution
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig as KhronosEGLConfig
import javax.microedition.khronos.opengles.GL10

class CameraGLRenderer(
    private val context: Context,
    private val depthEngine: MediaPipeDepthEngine,
    private val onSurfacesReady: (rear: SurfaceTexture, front: SurfaceTexture) -> Unit,
    private val onGpuFrameTimeMs: (Float) -> Unit,
    private val onThermalDropWarning: () -> Unit,
    private val onHistogramUpdated: (HistogramData) -> Unit
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "CameraGLRenderer"
        private const val THERMAL_THRESHOLD_MS = 41.0f
        private const val RACK_FOCUS_DURATION_SEC = 0.6f
    }

    private var colorProgram = 0
    private var bokehProgram = 0
    private var blitProgram = 0
    private var dualProgram = 0

    private var rearOesTex = 0
    private var frontOesTex = 0
    var rearSurfaceTexture: SurfaceTexture? = null
        private set
    var frontSurfaceTexture: SurfaceTexture? = null
        private set

    private var gradedTex = 0
    private var gradedFbo = 0
    private var bokehTex = 0
    private var bokehFbo = 0
    private var analysisTex = 0
    private var analysisFbo = 0
    private var depthMaskTex = 0
    private var depthTexWidth = 0
    private var depthTexHeight = 0

    private var fboWidth = 1080
    private var fboHeight = 1920
    private var viewWidth = 1080
    private var viewHeight = 1920

    private lateinit var quadBuffer: FloatBuffer
    private val identityMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val rearTexMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val frontTexMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    // Live render state
    @Volatile var cameraMode = CameraMode.PHOTO
    @Volatile var videoResolution = VideoResolution.FHD_1080P
    @Volatile var colorGrading = ColorGradingParams()
    @Volatile var apertureF = 2.8f
    @Volatile var dualCamLayout = DualCamLayout.PIP
    @Volatile var focusX = 0.5f
    @Volatile var focusY = 0.5f

    // Smooth 0.6s rack focus plane interpolation
    @Volatile private var targetFocusPlane = 1.0f
    private var currentFocusPlane = 1.0f
    private var lastFrameNanos = SystemClock.elapsedRealtimeNanos()

    // Depth mask buffer handoff from MediaPipe worker thread
    private val depthLock = Any()
    private var pendingDepthMask: DepthMaskFrame? = null
    private var hasValidDepthMask = false

    // Zero-copy MediaCodec Surface rendering on the same GL thread
    private val encoderLock = Any()
    private var encoderSurface: Surface? = null
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderWidth = 1080
    private var encoderHeight = 1920
    private var encoderNeedsSetup = false
    private var encoderNeedsTeardown = false

    // Performance & AI throttling counters
    private var frameCounter = 0L
    private var rollingGpuMs = 8.0f
    private var consecutiveSlowFrames = 0

    @Volatile private var rearFrameAvailable = false
    @Volatile private var frontFrameAvailable = false

    fun triggerRackFocus(normX: Float, normY: Float, rackToBackground: Boolean = false) {
        focusX = normX.coerceIn(0f, 1f)
        focusY = 1f - normY.coerceIn(0f, 1f)
        targetFocusPlane = if (rackToBackground) 0.0f else 1.0f
    }

    fun attachEncoderSurface(surface: Surface, width: Int, height: Int) {
        synchronized(encoderLock) {
            encoderSurface = surface
            encoderWidth = width
            encoderHeight = height
            encoderNeedsSetup = true
            encoderNeedsTeardown = false
        }
    }

    fun detachEncoderSurface() {
        synchronized(encoderLock) {
            encoderNeedsTeardown = true
            encoderNeedsSetup = false
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: KhronosEGLConfig?) {
        quadBuffer = ShaderUtils.createQuadBuffer()
        colorProgram = ShaderUtils.createProgram(context, "shaders/camera_oes.vert", "shaders/iphone_color_engine.frag")
        if (colorProgram == 0) {
            Log.w(TAG, "Falling back to ESSL 1.00 GL_OES_EGL_image_external shader")
            val fallbackVert = """
                attribute vec4 aPosition;
                attribute vec2 aTexCoord;
                uniform mat4 uMvpMatrix;
                uniform mat4 uTexMatrix;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = uMvpMatrix * aPosition;
                    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
                }
            """.trimIndent()
            val fallbackFrag = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTexCoord;
                uniform samplerExternalOES uTexture;
                uniform float uContrast;
                uniform float uWarmth;
                uniform float uExposureLift;
                void main() {
                    vec3 c = texture2D(uTexture, vTexCoord).rgb;
                    c.r *= (1.012 + uWarmth * 0.11);
                    c.g *= 0.980;
                    c.b *= (1.010 - uWarmth * 0.12);
                    c = clamp(c + vec3(uExposureLift * 0.35), 0.0, 1.0);
                    c = mix(c, c * c * (3.0 - 2.0 * c), clamp((uContrast - 1.0) * 1.4, 0.0, 0.85));
                    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
                }
            """.trimIndent()
            colorProgram = ShaderUtils.createProgramFromSource(fallbackVert, fallbackFrag, "oes_essl1_fallback")
        }
        bokehProgram = ShaderUtils.createProgram(context, "shaders/fullscreen_quad.vert", "shaders/cinematic_bokeh.frag")
        blitProgram = ShaderUtils.createProgram(context, "shaders/fullscreen_quad.vert", "shaders/iphone_color_engine_2d.frag")
        dualProgram = ShaderUtils.createProgram(context, "shaders/fullscreen_quad.vert", "shaders/dual_cam_composite.frag")

        rearOesTex = ShaderUtils.createOesTexture()
        frontOesTex = ShaderUtils.createOesTexture()

        val rSt = SurfaceTexture(rearOesTex).apply {
            setOnFrameAvailableListener { rearFrameAvailable = true }
        }
        val fSt = SurfaceTexture(frontOesTex).apply {
            setOnFrameAvailableListener { frontFrameAvailable = true }
        }
        rearSurfaceTexture = rSt
        frontSurfaceTexture = fSt

        val dTex = IntArray(1)
        GLES30.glGenTextures(1, dTex, 0)
        depthMaskTex = dTex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthMaskTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        analysisTex = ShaderUtils.createRgbaTexture(160, 90)
        analysisFbo = ShaderUtils.createFbo(analysisTex)
        allocateFbos(1080, 1920)
        onSurfacesReady(rSt, fSt)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        val targetW = viewWidth.coerceAtMost(1080)
        val targetH = viewHeight.coerceAtMost(1920)
        if (targetW != fboWidth || targetH != fboHeight) {
            allocateFbos(targetW, targetH)
        }
    }

    private fun allocateFbos(width: Int, height: Int) {
        fboWidth = width
        fboHeight = height
        if (gradedTex != 0) GLES30.glDeleteTextures(2, intArrayOf(gradedTex, bokehTex), 0)
        if (gradedFbo != 0) GLES30.glDeleteFramebuffers(2, intArrayOf(gradedFbo, bokehFbo), 0)
        gradedTex = ShaderUtils.createRgbaTexture(width, height)
        gradedFbo = ShaderUtils.createFbo(gradedTex)
        bokehTex = ShaderUtils.createRgbaTexture(width, height)
        bokehFbo = ShaderUtils.createFbo(bokehTex)
    }

    override fun onDrawFrame(gl: GL10?) {
        val frameStartNs = SystemClock.elapsedRealtimeNanos()
        val dtSec = ((frameStartNs - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        lastFrameNanos = frameStartNs

        // Smooth 0.6s Rack Focus interpolation
        val lerpAlpha = (dtSec / RACK_FOCUS_DURATION_SEC).coerceIn(0f, 1f)
        currentFocusPlane += (targetFocusPlane - currentFocusPlane) * lerpAlpha

        if (rearFrameAvailable) {
            rearFrameAvailable = false
            runCatching {
                rearSurfaceTexture?.updateTexImage()
                rearSurfaceTexture?.getTransformMatrix(rearTexMatrix)
            }
        }
        if (frontFrameAvailable) {
            frontFrameAvailable = false
            runCatching {
                frontSurfaceTexture?.updateTexImage()
                frontSurfaceTexture?.getTransformMatrix(frontTexMatrix)
            }
        }

        uploadPendingDepthMask()

        val grading = colorGrading
        val bokehEnabled = (cameraMode == CameraMode.PORTRAIT) ||
            (cameraMode == CameraMode.CINEMATIC && videoResolution != VideoResolution.UHD_4K)

        // Pass 1: Render Camera OES (or Dual-Cam Composite) + Apple Color Engine into gradedFbo
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, gradedFbo)
        GLES30.glViewport(0, 0, fboWidth, fboHeight)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        if (cameraMode == CameraMode.DUAL && dualProgram != 0) {
            GLES30.glUseProgram(dualProgram)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(dualProgram, "uMvpMatrix"), 1, false, identityMatrix, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(dualProgram, "uRearTexMatrix"), 1, false, rearTexMatrix, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(dualProgram, "uFrontTexMatrix"), 1, false, frontTexMatrix, 0)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(dualProgram, "uDualLayout"), if (dualCamLayout == DualCamLayout.SPLIT_VIEW) 1 else 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(dualProgram, "uResolution"), fboWidth.toFloat(), fboHeight.toFloat())

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, rearOesTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(dualProgram, "uRearTex"), 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, frontOesTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(dualProgram, "uFrontTex"), 1)
            ShaderUtils.drawQuad(dualProgram, quadBuffer)
        } else if (colorProgram != 0) {
            GLES30.glUseProgram(colorProgram)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(colorProgram, "uMvpMatrix"), 1, false, identityMatrix, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(colorProgram, "uTexMatrix"), 1, false, rearTexMatrix, 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(colorProgram, "uTexelSize"), 1f / fboWidth, 1f / fboHeight)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(colorProgram, "uStyleMode"), grading.style.id)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uContrast"), grading.contrast)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uWarmth"), grading.warmth)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uVibrance"), grading.vibrance)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uExposureLift"), grading.exposureLift)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uClarity"), grading.clarity)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uFocusPeaking"), if (grading.focusPeakingEnabled && cameraMode == CameraMode.PRO) 1f else 0f)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProgram, "uPeakThreshold"), 0.16f)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, rearOesTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(colorProgram, "uTexture"), 0)
            ShaderUtils.drawQuad(colorProgram, quadBuffer)
        }

        // Periodic low-res feed to MediaPipe GPU Depth Engine & RGB Histogram (every 4th frame)
        frameCounter++
        val needHistogram = cameraMode == CameraMode.PRO
        if ((bokehEnabled || needHistogram) && frameCounter % 4L == 0L) {
            dispatchAsyncAnalysis(bokehEnabled, needHistogram)
        }

        // Pass 2: 16-Tap Golden-Angle Aperture Bokeh into bokehFbo (when active)
        val outputTex = if (bokehEnabled && bokehProgram != 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bokehFbo)
            GLES30.glViewport(0, 0, fboWidth, fboHeight)
            GLES30.glUseProgram(bokehProgram)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(bokehProgram, "uMvpMatrix"), 1, false, identityMatrix, 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(bokehProgram, "uTexelSize"), 1f / fboWidth, 1f / fboHeight)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(bokehProgram, "uAperture"), apertureF)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(bokehProgram, "uFocusPoint"), focusX, focusY)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(bokehProgram, "uFocusPlane"), currentFocusPlane)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(bokehProgram, "uHasMask"), if (hasValidDepthMask) 1f else 0f)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gradedTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(bokehProgram, "uColorTex"), 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthMaskTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(bokehProgram, "uDepthMaskTex"), 1)

            ShaderUtils.drawQuad(bokehProgram, quadBuffer)
            bokehTex
        } else {
            gradedTex
        }

        // Pass 3: Blit final texture to GLSurfaceView default display framebuffer (FBO 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        drawPassThrough2D(outputTex)

        // Pass 4: Zero-Copy Blit to HardwareVideoEncoder Input Surface on the SAME EGL Context
        blitToEncoderIfActive(outputTex, frameStartNs)

        // Monitor GPU frame render time for Thermal / Frame-Drop Guard (>41ms in 1080p Cinematic)
        val frameMs = (SystemClock.elapsedRealtimeNanos() - frameStartNs) / 1_000_000f
        rollingGpuMs = rollingGpuMs * 0.85f + frameMs * 0.15f
        if (frameCounter % 15L == 0L) {
            onGpuFrameTimeMs(rollingGpuMs)
        }
        if (cameraMode == CameraMode.CINEMATIC && videoResolution == VideoResolution.FHD_1080P && rollingGpuMs > THERMAL_THRESHOLD_MS) {
            consecutiveSlowFrames++
            if (consecutiveSlowFrames == 24) {
                onThermalDropWarning()
            }
        } else {
            consecutiveSlowFrames = 0
        }
    }

    private fun drawPassThrough2D(textureId: Int) {
        if (blitProgram == 0) return
        GLES30.glUseProgram(blitProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(blitProgram, "uMvpMatrix"), 1, false, identityMatrix, 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(blitProgram, "uTexelSize"), 1f / fboWidth, 1f / fboHeight)
        // Neutral pass-through values since Pass 1 already graded the frame
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blitProgram, "uStyleMode"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(blitProgram, "uContrast"), 1.0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(blitProgram, "uWarmth"), 0.0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(blitProgram, "uVibrance"), 1.0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(blitProgram, "uExposureLift"), 0.0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(blitProgram, "uClarity"), 0.0f)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blitProgram, "uTexture"), 0)
        ShaderUtils.drawQuad(blitProgram, quadBuffer)
    }

    private fun blitToEncoderIfActive(textureId: Int, ptsNanos: Long) {
        val display = EGL14.eglGetCurrentDisplay()
        val drawSurf = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val readSurf = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        val ctx = EGL14.eglGetCurrentContext()
        if (display == EGL14.EGL_NO_DISPLAY || ctx == EGL14.EGL_NO_CONTEXT) return

        synchronized(encoderLock) {
            if (encoderNeedsTeardown) {
                if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(display, encoderEglSurface)
                    encoderEglSurface = EGL14.EGL_NO_SURFACE
                }
                encoderSurface = null
                encoderNeedsTeardown = false
            }

            if (encoderNeedsSetup) {
                val surf = encoderSurface
                if (surf != null && surf.isValid) {
                    val cfg = chooseRecordableConfig(display)
                    if (cfg != null) {
                        val attribs = intArrayOf(EGL14.EGL_NONE)
                        encoderEglSurface = EGL14.eglCreateWindowSurface(display, cfg, surf, attribs, 0)
                    }
                }
                encoderNeedsSetup = false
            }

            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                if (EGL14.eglMakeCurrent(display, encoderEglSurface, encoderEglSurface, ctx)) {
                    GLES30.glViewport(0, 0, encoderWidth, encoderHeight)
                    drawPassThrough2D(textureId)
                    EGLExt.eglPresentationTimeANDROID(display, encoderEglSurface, ptsNanos)
                    EGL14.eglSwapBuffers(display, encoderEglSurface)
                    EGL14.eglMakeCurrent(display, drawSurf, readSurf, ctx)
                }
            }
        }
    }

    private fun chooseRecordableConfig(display: EGLDisplay): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            return configs[0]
        }
        return null
    }

    private fun dispatchAsyncAnalysis(needDepth: Boolean, needHistogram: Boolean) {
        if (analysisFbo == 0) return
        val sampleW = 160
        val sampleH = 90
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, analysisFbo)
        GLES30.glViewport(0, 0, sampleW, sampleH)
        drawPassThrough2D(gradedTex)

        val buf = ByteBuffer.allocateDirect(sampleW * sampleH * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, sampleW, sampleH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val bmp = Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        depthEngine.processFrameAsync(
            bitmap = bmp,
            computeDepthMask = needDepth,
            computeHistogram = needHistogram,
            focusX = focusX,
            focusY = 1f - focusY,
            onDepthMask = { frame ->
                synchronized(depthLock) {
                    pendingDepthMask = frame
                }
            },
            onHistogram = onHistogramUpdated
        )
    }

    private fun uploadPendingDepthMask() {
        val frame = synchronized(depthLock) {
            pendingDepthMask.also { pendingDepthMask = null }
        } ?: return

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthMaskTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        if (frame.width != depthTexWidth || frame.height != depthTexHeight) {
            depthTexWidth = frame.width
            depthTexHeight = frame.height
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_R8,
                frame.width,
                frame.height,
                0,
                GLES30.GL_RED,
                GLES30.GL_UNSIGNED_BYTE,
                frame.buffer
            )
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                0,
                0,
                frame.width,
                frame.height,
                GLES30.GL_RED,
                GLES30.GL_UNSIGNED_BYTE,
                frame.buffer
            )
        }
        hasValidDepthMask = true
    }

    fun release() {
        runCatching { rearSurfaceTexture?.release() }
        runCatching { frontSurfaceTexture?.release() }
        rearSurfaceTexture = null
        frontSurfaceTexture = null
    }
}
