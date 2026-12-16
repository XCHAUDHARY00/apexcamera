package com.example.render

import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import com.example.model.ColorGradingParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Offscreen OpenGL ES 3.0 Mertens Exposure Fusion + Apple Photonic Color Grading Engine.
 * Merges 3 burst frames (-1.5 EV, 0 EV, +1.2 EV) directly on Mali-G68 GPU via multi-texture FBO,
 * with a clean CPU fallback if headless EGL pbuffer is unavailable.
 */
class MertensFusionEngine(private val context: Context) {

    companion object {
        private const val TAG = "MertensFusionEngine"
    }

    fun fuseAndGrade(
        under: Bitmap,
        base: Bitmap,
        over: Bitmap,
        grading: ColorGradingParams
    ): Bitmap {
        val gpuResult = runCatching {
            runGpuMertensAndGrade(under, base, over, grading)
        }.onFailure {
            Log.w(TAG, "GPU Mertens fallback to CPU path: ${it.message}")
        }.getOrNull()

        return gpuResult ?: runCpuMertensFallback(under, base, over)
    }

    fun gradeSingleBitmap(source: Bitmap, grading: ColorGradingParams): Bitmap {
        return runCatching {
            runGpuSingleGrade(source, grading)
        }.getOrElse { source }
    }

    private fun runGpuMertensAndGrade(
        under: Bitmap,
        base: Bitmap,
        over: Bitmap,
        grading: ColorGradingParams
    ): Bitmap {
        val width = base.width
        val height = base.height
        val egl = initOffscreenEgl(width, height) ?: error("EGL pbuffer unavailable")
        try {
            val mertensProg = ShaderUtils.createProgram(
                context,
                "shaders/fullscreen_quad.vert",
                "shaders/mertens_fusion.frag"
            )
            val colorProg = ShaderUtils.createProgram(
                context,
                "shaders/fullscreen_quad.vert",
                "shaders/iphone_color_engine_2d.frag"
            )
            if (mertensProg == 0 || colorProg == 0) error("Shader link failed")

            val texUnder = uploadBitmapTexture(under)
            val texBase = uploadBitmapTexture(base)
            val texOver = uploadBitmapTexture(over)

            val fusedTex = ShaderUtils.createRgbaTexture(width, height)
            val fusedFbo = ShaderUtils.createFbo(fusedTex)

            val finalTex = ShaderUtils.createRgbaTexture(width, height)
            val finalFbo = ShaderUtils.createFbo(finalTex)

            val quad = ShaderUtils.createQuadBuffer()
            val identity = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

            // Pass 1: Multi-texture Mertens Exposure Fusion -> fusedFbo
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fusedFbo)
            GLES30.glViewport(0, 0, width, height)
            GLES30.glUseProgram(mertensProg)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(mertensProg, "uMvpMatrix"), 1, false, identity, 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(mertensProg, "uTexelSize"), 1f / width, 1f / height)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texUnder)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(mertensProg, "uTexUnder"), 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texBase)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(mertensProg, "uTexBase"), 1)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texOver)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(mertensProg, "uTexOver"), 2)

            ShaderUtils.drawQuad(mertensProg, quad)

            // Pass 2: Apple Color Science -> finalFbo
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, finalFbo)
            GLES30.glUseProgram(colorProg)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(colorProg, "uMvpMatrix"), 1, false, identity, 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(colorProg, "uTexelSize"), 1f / width, 1f / height)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(colorProg, "uStyleMode"), grading.style.id)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uContrast"), grading.contrast)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uWarmth"), grading.warmth)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uVibrance"), grading.vibrance)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uExposureLift"), grading.exposureLift)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uClarity"), grading.clarity)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fusedTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(colorProg, "uTexture"), 0)
            ShaderUtils.drawQuad(colorProg, quad)

            val outBitmap = readFboToBitmap(width, height)

            GLES30.glDeleteTextures(5, intArrayOf(texUnder, texBase, texOver, fusedTex, finalTex), 0)
            GLES30.glDeleteFramebuffers(2, intArrayOf(fusedFbo, finalFbo), 0)
            GLES30.glDeleteProgram(mertensProg)
            GLES30.glDeleteProgram(colorProg)
            return outBitmap
        } finally {
            releaseOffscreenEgl(egl)
        }
    }

    private fun runGpuSingleGrade(source: Bitmap, grading: ColorGradingParams): Bitmap {
        val width = source.width
        val height = source.height
        val egl = initOffscreenEgl(width, height) ?: return source
        try {
            val colorProg = ShaderUtils.createProgram(
                context,
                "shaders/fullscreen_quad.vert",
                "shaders/iphone_color_engine_2d.frag"
            )
            if (colorProg == 0) return source
            val texSrc = uploadBitmapTexture(source)
            val outTex = ShaderUtils.createRgbaTexture(width, height)
            val outFbo = ShaderUtils.createFbo(outTex)
            val quad = ShaderUtils.createQuadBuffer()
            val identity = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo)
            GLES30.glViewport(0, 0, width, height)
            GLES30.glUseProgram(colorProg)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(colorProg, "uMvpMatrix"), 1, false, identity, 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(colorProg, "uTexelSize"), 1f / width, 1f / height)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(colorProg, "uStyleMode"), grading.style.id)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uContrast"), grading.contrast)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uWarmth"), grading.warmth)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uVibrance"), grading.vibrance)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uExposureLift"), grading.exposureLift)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(colorProg, "uClarity"), grading.clarity)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texSrc)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(colorProg, "uTexture"), 0)
            ShaderUtils.drawQuad(colorProg, quad)

            val outBitmap = readFboToBitmap(width, height)
            GLES30.glDeleteTextures(2, intArrayOf(texSrc, outTex), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(outFbo), 0)
            GLES30.glDeleteProgram(colorProg)
            return outBitmap
        } finally {
            releaseOffscreenEgl(egl)
        }
    }

    private fun uploadBitmapTexture(bitmap: Bitmap): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        return tex[0]
    }

    private fun readFboToBitmap(width: Int, height: Int): Bitmap {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        buffer.rewind()
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.copyPixelsFromBuffer(buffer)
        return out
    }

    private fun runCpuMertensFallback(under: Bitmap, base: Bitmap, over: Bitmap): Bitmap {
        val w = base.width
        val h = base.height
        val count = w * h
        val pU = IntArray(count)
        val pB = IntArray(count)
        val pO = IntArray(count)
        under.getPixels(pU, 0, w, 0, 0, w, h)
        base.getPixels(pB, 0, w, 0, 0, w, h)
        over.getPixels(pO, 0, w, 0, 0, w, h)
        val out = IntArray(count)

        for (i in 0 until count) {
            val wu = pixelWeight(pU[i])
            val wb = pixelWeight(pB[i]) + 0.08f
            val wo = pixelWeight(pO[i])
            val sum = wu + wb + wo + 1e-5f

            val r = (((pU[i] shr 16) and 0xFF) * wu + ((pB[i] shr 16) and 0xFF) * wb + ((pO[i] shr 16) and 0xFF) * wo) / sum
            val g = (((pU[i] shr 8) and 0xFF) * wu + ((pB[i] shr 8) and 0xFF) * wb + ((pO[i] shr 8) and 0xFF) * wo) / sum
            val b = ((pU[i] and 0xFF) * wu + (pB[i] and 0xFF) * wb + (pO[i] and 0xFF) * wo) / sum

            out[i] = (0xFF shl 24) or
                (r.toInt().coerceIn(0, 255) shl 16) or
                (g.toInt().coerceIn(0, 255) shl 8) or
                b.toInt().coerceIn(0, 255)
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun pixelWeight(argb: Int): Float {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val mean = (r + g + b) / 3f
        val sat = sqrt(((r - mean) * (r - mean) + (g - mean) * (g - mean) + (b - mean) * (b - mean)) / 3f) + 0.05f
        val er = exp(-0.5f * ((r - 0.5f) / 0.22f) * ((r - 0.5f) / 0.22f))
        val eg = exp(-0.5f * ((g - 0.5f) / 0.22f) * ((g - 0.5f) / 0.22f))
        val eb = exp(-0.5f * ((b - 0.5f) / 0.22f) * ((b - 0.5f) / 0.22f))
        return sat * (er * eg * eb + 0.001f) * (1f - abs(mean - 0.5f) * 0.2f)
    }

    private data class OffscreenEgl(
        val display: EGLDisplay,
        val context: EGLContext,
        val surface: EGLSurface
    )

    private fun initOffscreenEgl(width: Int, height: Int): OffscreenEgl? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
            return null
        }
        val config = configs[0] ?: return null
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) return null

        val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE)
        val surface = EGL14.eglCreatePbufferSurface(display, config, pbufAttribs, 0)
        if (surface == EGL14.EGL_NO_SURFACE) return null

        if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) return null
        return OffscreenEgl(display, eglContext, surface)
    }

    private fun releaseOffscreenEgl(egl: OffscreenEgl) {
        EGL14.eglMakeCurrent(egl.display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(egl.display, egl.surface)
        EGL14.eglDestroyContext(egl.display, egl.context)
        EGL14.eglTerminate(egl.display)
    }
}
