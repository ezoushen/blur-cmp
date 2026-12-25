package io.github.ezoushen.blur.engine

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import android.util.Log
import android.view.Surface
import androidx.annotation.RequiresApi
import io.github.ezoushen.blur.algorithm.OpenGLBlurProgramBinaryCache
import io.github.ezoushen.blur.algorithm.OpenGLBlurShaders
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.intensityAt
import io.github.ezoushen.blur.util.traced
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/**
 * Shared off-thread OpenGL ES engine for API 29–30 `Modifier.backdropBlur` and `Modifier.contentBlur`.
 *
 * Unlike [BackdropRenderer] (which owns one [EGLContext] per full-screen overlay), every active
 * [LayerBlurSlot] shares this single EGL context, compiled shader set, and scratch FBO pyramid cache
 * on [BackdropRenderers.handler]'s GL thread. Multiple modifiers on screen therefore avoid per-instance
 * EGL context switches and duplicated scratch FBOs.
 *
 * All methods except [available] and [LayerBlurSlot.post] are confined to [BackdropRenderers.handler].
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal object LayerBlurGlEngine {
    private const val TAG = "LayerBlurGlEngine"
    private const val MAX_UNIFORM_ITERATIONS = 8
    private const val MAX_PYRAMID_LEVELS = 6
    private const val RAMP_WIDTH = 33
    private const val MAX_CACHED_PYRAMIDS = 4
    private const val LN_2 = 0.693147180559945
    private const val BASE_UNIFORM_SIGMA = 1.0f
    internal const val BASE_PROGRESSIVE_SIGMA = 1.5f
    private const val MIN_OFFSET = 0.5f
    private const val MAX_OFFSET = 2.0f

    @Volatile
    var available: Boolean = true

    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var eglConfig: EGLConfig? = null
    private var isEs3 = false
    private var programCache: OpenGLBlurProgramBinaryCache? = null
    private var canUseProgramBinary = false
    private var glVendor = ""
    private var glRenderer = ""
    private var glVersion = ""
    private var isInitialized = false
    private var watchesMemory = false

    internal var contextGeneration = 0
        private set

    private var activeSlots = 0

    // Shared compiled programs
    private var downsampleProgram = 0
    private var downsampleExternalProgram = 0
    private var upsampleProgram = 0
    private var blitExternalProgram = 0
    private var progressiveProgram = 0

    // Cached attribute / uniform locations
    private var dsHalfPixelLoc = -1
    private var dsPositionLoc = -1
    private var dsTexCoordLoc = -1
    private var dsTextureLoc = -1

    private var dsExtHalfPixelLoc = -1
    private var dsExtPositionLoc = -1
    private var dsExtTexCoordLoc = -1
    private var dsExtTextureLoc = -1

    private var usHalfPixelLoc = -1
    private var usPositionLoc = -1
    private var usTexCoordLoc = -1
    private var usTextureLoc = -1

    private var blitExtPositionLoc = -1
    private var blitExtTexCoordLoc = -1
    private var blitExtTextureLoc = -1

    private var progPositionLoc = -1
    private var progTexCoordLoc = -1
    private var progRampLoc = -1
    private var progLevelLocs = IntArray(MAX_PYRAMID_LEVELS + 1) { -1 }
    private var progGradientTypeLoc = -1
    private var progSizeLoc = -1
    private var progStartLoc = -1
    private var progEndLoc = -1
    private var progCenterLoc = -1
    private var progRadiusPxLoc = -1
    private var progMaxSigmaLoc = -1
    private var progMaxLevelLoc = -1
    private var progBaseSigmaLoc = -1

    private var rampTexture = 0
    private val rampBytes = ByteBuffer.allocateDirect(RAMP_WIDTH * 4)

    /** Small LRU cache of scratch downsample/pyramid FBOs keyed by `(baseW, baseH)`. */
    private val scratchCache = LinkedHashMap<Long, ScratchPyramid>(MAX_CACHED_PYRAMIDS + 1, 0.75f, true)

    private val vertexBuffer: FloatBuffer by lazy {
        ByteBuffer.allocateDirect(QUAD_VERTICES.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_VERTICES)
                position(0)
            }
    }

    private val texCoordBuffer: FloatBuffer by lazy {
        ByteBuffer.allocateDirect(QUAD_TEX_COORDS.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_TEX_COORDS)
                position(0)
            }
    }

    private val texCoordFlippedBuffer: FloatBuffer by lazy {
        ByteBuffer.allocateDirect(QUAD_TEX_COORDS_FLIPPED.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_TEX_COORDS_FLIPPED)
                position(0)
            }
    }

    fun ensureReady(context: Context): Boolean {
        if (!available) return false
        val app = context.applicationContext ?: context
        if (!watchesMemory) {
            watchesMemory = true
            app.registerComponentCallbacks(DropInBackground)
        }
        if (!isInitialized) {
            if (!initEGL(app)) {
                releaseAll()
                return false
            }
            if (!initShaders()) {
                releaseAll()
                return false
            }
            initRampTexture()
            isInitialized = true
        }
        return makeCurrentOn(eglSurface)
    }

    fun createSlot(context: Context): LayerBlurSlot? {
        if (!ensureReady(context)) return null
        activeSlots++
        return LayerBlurSlot(context.applicationContext ?: context)
    }

    internal fun onSlotReleased() {
        activeSlots = (activeSlots - 1).coerceAtLeast(0)
        if (activeSlots == 0) {
            // Keep EGL context + programs warm for quick reuse, but trim excess scratch pyramids.
            trimScratchCache(maxEntries = 1)
        }
    }

    internal fun createExternalTexture(): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        val id = tex[0]
        if (id != 0) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        }
        return id
    }

    internal fun deleteTexture(id: Int) {
        if (id == 0 || !isInitialized) return
        if (makeCurrentOn(eglSurface)) {
            GLES20.glDeleteTextures(1, intArrayOf(id), 0)
        }
    }

    internal fun createWindowSurface(surface: Surface): EGLSurface? {
        val display = eglDisplay ?: return null
        val config = eglConfig ?: return null
        val ws = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        return if (ws == null || ws == EGL14.EGL_NO_SURFACE) null else ws
    }

    internal fun destroyWindowSurface(surface: EGLSurface?) {
        val display = eglDisplay ?: return
        if (surface != null && surface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, surface)
        }
    }

    internal fun makeCurrent(): Boolean = makeCurrentOn(eglSurface)

    /**
     * Renders a uniform Dual Kawase blur of [externalTexture] (size [captureWidth]×[captureHeight])
     * into [windowSurface] (size [outWidth]×[outHeight]).
     *
     * [sigmaCap] is the desired Gaussian standard deviation in capture-buffer pixels.
     */
    internal fun renderUniform(
        externalTexture: Int,
        captureWidth: Int,
        captureHeight: Int,
        windowSurface: EGLSurface,
        outWidth: Int,
        outHeight: Int,
        sigmaCap: Float,
    ): Boolean {
        if (!makeCurrentOn(eglSurface)) return false

        // Sub-pixel / zero blur: direct passthrough blit.
        if (sigmaCap <= 0.1f) {
            if (!makeCurrentOn(windowSurface)) return false
            return try {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, outWidth, outHeight)
                GLES20.glUseProgram(blitExternalProgram)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
                drawQuad(blitExtPositionLoc, blitExtTexCoordLoc, blitExtTextureLoc, flipY = true)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
                GLES20.glFinish()
                EGL14.eglSwapBuffers(eglDisplay, windowSurface)
            } finally {
                makeCurrentOn(eglSurface)
            }
        }

        val (iterations, offset) = calculateUniformParams(sigmaCap)
        val pyramid = obtainScratch(captureWidth, captureHeight, needProgressive = false) ?: return false

        // Downsample chain: externalTexture -> down[1] -> ... -> down[iterations]
        var srcTex = externalTexture
        var cw = captureWidth
        var ch = captureHeight
        for (i in 0 until iterations) {
            val tw = (cw / 2).coerceAtLeast(1)
            val th = (ch / 2).coerceAtLeast(1)
            val isExt = i == 0
            val program = if (isExt) downsampleExternalProgram else downsampleProgram
            val target = if (isExt) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
            val halfLoc = if (isExt) dsExtHalfPixelLoc else dsHalfPixelLoc
            val posLoc = if (isExt) dsExtPositionLoc else dsPositionLoc
            val tcLoc = if (isExt) dsExtTexCoordLoc else dsTexCoordLoc
            val texLoc = if (isExt) dsExtTextureLoc else dsTextureLoc

            GLES20.glUseProgram(program)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pyramid.downFbs[i + 1])
            GLES20.glViewport(0, 0, tw, th)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(target, srcTex)
            GLES20.glUniform2f(halfLoc, offset * 0.5f / cw, offset * 0.5f / ch)
            drawQuad(posLoc, tcLoc, texLoc, flipY = false)
            if (isExt) GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

            srcTex = pyramid.downTexs[i + 1]
            cw = tw
            ch = th
        }

        // Upsample chain: down[iterations] -> ... -> windowSurface
        GLES20.glUseProgram(upsampleProgram)
        for (i in iterations - 1 downTo 0) {
            val isLast = i == 0
            val tw = if (isLast) outWidth else (captureWidth shr i).coerceAtLeast(1)
            val th = if (isLast) outHeight else (captureHeight shr i).coerceAtLeast(1)

            if (isLast) {
                if (!makeCurrentOn(windowSurface)) return false
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            } else {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pyramid.downFbs[i])
            }
            GLES20.glViewport(0, 0, tw, th)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES20.glUniform2f(usHalfPixelLoc, offset * 0.5f / cw, offset * 0.5f / ch)
            drawQuad(usPositionLoc, usTexCoordLoc, usTextureLoc, flipY = isLast)

            if (!isLast) {
                srcTex = pyramid.downTexs[i]
                cw = tw
                ch = th
            }
        }

        return try {
            GLES20.glFinish()
            EGL14.eglSwapBuffers(eglDisplay, windowSurface)
        } finally {
            makeCurrentOn(eglSurface)
        }
    }

    /**
     * Renders a progressive (gradient) blur of [externalTexture] into [windowSurface].
     *
     * Builds a single downsample chain (`down[0..maxLevel]`), applies one 9-tap Dual Kawase
     * smooth upsample per level into compact half-scale textures (`pyr[1..maxLevel]`), and
     * composites all levels in one branchless pass using a 33-texel 1D ramp texture for [gradient].
     */
    internal fun renderProgressive(
        externalTexture: Int,
        captureWidth: Int,
        captureHeight: Int,
        windowSurface: EGLSurface,
        outWidth: Int,
        outHeight: Int,
        maxSigmaCap: Float,
        gradient: BlurGradientType,
    ): Boolean {
        if (!makeCurrentOn(eglSurface)) return false

        val maxLevel = if (maxSigmaCap <= BASE_PROGRESSIVE_SIGMA) {
            1
        } else {
            ceil(1.0 + ln((maxSigmaCap / BASE_PROGRESSIVE_SIGMA).toDouble()) / LN_2)
                .toInt()
                .coerceIn(1, MAX_PYRAMID_LEVELS)
        }

        val pyramid = obtainScratch(captureWidth, captureHeight, needProgressive = true) ?: return false

        // Level 0: sharp copy from external OES texture into down[0]
        GLES20.glUseProgram(blitExternalProgram)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pyramid.downFbs[0])
        GLES20.glViewport(0, 0, captureWidth, captureHeight)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
        drawQuad(blitExtPositionLoc, blitExtTexCoordLoc, blitExtTextureLoc, flipY = false)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        // Downsample chain: down[0] -> down[1] -> ... -> down[maxLevel]
        GLES20.glUseProgram(downsampleProgram)
        var cw = captureWidth
        var ch = captureHeight
        for (i in 0 until maxLevel) {
            val tw = (cw / 2).coerceAtLeast(1)
            val th = (ch / 2).coerceAtLeast(1)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pyramid.downFbs[i + 1])
            GLES20.glViewport(0, 0, tw, th)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pyramid.downTexs[i])
            GLES20.glUniform2f(dsHalfPixelLoc, 0.5f / cw, 0.5f / ch)
            drawQuad(dsPositionLoc, dsTexCoordLoc, dsTextureLoc, flipY = false)
            cw = tw
            ch = th
        }

        // Single-step smooth upsample for each level k = 1..maxLevel: down[k] -> pyr[k] at size of down[k-1].
        GLES20.glUseProgram(upsampleProgram)
        for (k in 1..maxLevel) {
            val srcW = (captureWidth shr k).coerceAtLeast(1)
            val srcH = (captureHeight shr k).coerceAtLeast(1)
            val dstW = (captureWidth shr (k - 1)).coerceAtLeast(1)
            val dstH = (captureHeight shr (k - 1)).coerceAtLeast(1)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pyramid.pyrFbs!![k])
            GLES20.glViewport(0, 0, dstW, dstH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pyramid.downTexs[k])
            GLES20.glUniform2f(usHalfPixelLoc, 0.5f / srcW, 0.5f / srcH)
            drawQuad(usPositionLoc, usTexCoordLoc, usTextureLoc, flipY = false)
        }

        // Upload 33-texel 1D intensity ramp for arbitrary gradient stops / easing
        uploadRamp(gradient)

        // Composite directly into windowSurface (flipY = true aligns vTexCoord.y = 0 at top, 1 at bottom)
        if (!makeCurrentOn(windowSurface)) return false
        return try {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, outWidth, outHeight)
            GLES20.glUseProgram(progressiveProgram)

            // Unit 0: ramp texture
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rampTexture)
            GLES20.glUniform1i(progRampLoc, 0)

            // Units 1..7: level 0 (sharp) + levels 1..6 (unused upper levels bind maxLevel so branchless fetches stay valid)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pyramid.downTexs[0])
            GLES20.glUniform1i(progLevelLocs[0], 1)
            for (k in 1..MAX_PYRAMID_LEVELS) {
                val clamped = k.coerceAtMost(maxLevel)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1 + k)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pyramid.pyrTexs!![clamped])
                GLES20.glUniform1i(progLevelLocs[k], 1 + k)
            }

            val maxDim = maxOf(outWidth, outHeight).toFloat().coerceAtLeast(1f)
            GLES20.glUniform2f(progSizeLoc, outWidth.toFloat() / maxDim, outHeight.toFloat() / maxDim)
            when (gradient) {
                is BlurGradientType.Linear -> {
                    GLES20.glUniform1f(progGradientTypeLoc, 0f)
                    GLES20.glUniform2f(progStartLoc, gradient.startX, gradient.startY)
                    GLES20.glUniform2f(progEndLoc, gradient.endX, gradient.endY)
                }
                is BlurGradientType.Radial -> {
                    GLES20.glUniform1f(progGradientTypeLoc, 1f)
                    GLES20.glUniform2f(progCenterLoc, gradient.centerX, gradient.centerY)
                    GLES20.glUniform1f(progRadiusPxLoc, gradient.radius.coerceAtLeast(1f / maxDim))
                }
            }
            GLES20.glUniform1f(progMaxSigmaLoc, maxSigmaCap.coerceAtLeast(0f))
            GLES20.glUniform1f(progMaxLevelLoc, maxLevel.toFloat())
            GLES20.glUniform1f(progBaseSigmaLoc, BASE_PROGRESSIVE_SIGMA)

            drawQuadRaw(progPositionLoc, progTexCoordLoc, flipY = true)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glFinish()
            EGL14.eglSwapBuffers(eglDisplay, windowSurface)
        } finally {
            makeCurrentOn(eglSurface)
        }
    }

    private fun uploadRamp(gradient: BlurGradientType) {
        rampBytes.clear()
        for (i in 0 until RAMP_WIDTH) {
            val pos = i / (RAMP_WIDTH - 1f)
            val intensity = gradient.intensityAt(pos).coerceIn(0f, 1f)
            val v = (intensity * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
            rampBytes.put(v)
            rampBytes.put(v)
            rampBytes.put(v)
            rampBytes.put(255.toByte())
        }
        rampBytes.rewind()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rampTexture)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        GLES20.glTexSubImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            0,
            0,
            RAMP_WIDTH,
            1,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            rampBytes,
        )
    }

    private fun calculateUniformParams(sigmaCap: Float): Pair<Int, Float> {
        val normalized = (sigmaCap / BASE_UNIFORM_SIGMA).coerceAtLeast(1.0f)
        val log2Radius = ln(normalized.toDouble()) / LN_2
        val iterations = floor(log2Radius).toInt().coerceIn(1, MAX_UNIFORM_ITERATIONS)
        val base = 2.0.pow(iterations.toDouble()).toFloat()
        val offset = (normalized / base).coerceIn(MIN_OFFSET, MAX_OFFSET)
        return iterations to offset
    }

    private fun drawQuad(posLoc: Int, tcLoc: Int, texLoc: Int, flipY: Boolean) {
        GLES20.glUniform1i(texLoc, 0)
        drawQuadRaw(posLoc, tcLoc, flipY)
    }

    private fun drawQuadRaw(posLoc: Int, tcLoc: Int, flipY: Boolean) {
        val tcBuf = if (flipY) texCoordFlippedBuffer else texCoordBuffer
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(tcLoc)
        GLES20.glVertexAttribPointer(tcLoc, 2, GLES20.GL_FLOAT, false, 0, tcBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(tcLoc)
    }

    private fun obtainScratch(width: Int, height: Int, needProgressive: Boolean): ScratchPyramid? {
        val key = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
        val existing = scratchCache[key]
        if (existing != null) {
            if (needProgressive && existing.pyrTexs == null) {
                if (!existing.allocateProgressive(width, height)) return null
            }
            return existing
        }
        val created = ScratchPyramid.create(width, height, needProgressive) ?: return null
        scratchCache[key] = created
        trimScratchCache(MAX_CACHED_PYRAMIDS)
        return created
    }

    private fun trimScratchCache(maxEntries: Int) {
        if (scratchCache.size <= maxEntries) return
        if (!makeCurrentOn(eglSurface)) {
            scratchCache.clear()
            return
        }
        val iter = scratchCache.entries.iterator()
        while (scratchCache.size > maxEntries && iter.hasNext()) {
            val entry = iter.next()
            entry.value.release()
            iter.remove()
        }
    }

    private fun initEGL(app: Context): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

        if (tryConfigureContext(es3 = true)) {
            isEs3 = true
        } else if (tryConfigureContext(es3 = false)) {
            isEs3 = false
        } else {
            return false
        }

        eglSurface = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0,
        )
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return false
        if (!makeCurrentOn(eglSurface)) return false

        glVendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty()
        glRenderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
        glVersion = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
        val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        if (!extensions.contains("GL_OES_EGL_image_external")) return false
        canUseProgramBinary = isEs3 && extensions.contains("GL_OES_get_program_binary")
        if (canUseProgramBinary) {
            programCache = OpenGLBlurProgramBinaryCache(app.cacheDir)
        }
        return true
    }

    private fun tryConfigureContext(es3: Boolean): Boolean {
        val configAttribs = if (es3) OpenGLBlurShaders.EGL_CONFIG_ATTRIBS_ES3 else OpenGLBlurShaders.EGL_CONFIG_ATTRIBS_ES2
        val ctxAttribs = if (es3) OpenGLBlurShaders.EGL_CONTEXT_ATTRIBS_ES3 else OpenGLBlurShaders.EGL_CONTEXT_ATTRIBS_ES2
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)) return false
        val config = configs[0] ?: return false
        val ctx = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) return false
        eglConfig = config
        eglContext = ctx
        contextGeneration++
        return true
    }

    private fun makeCurrentOn(surface: EGLSurface?): Boolean {
        val display = eglDisplay ?: return false
        val ctx = eglContext ?: return false
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) return false
        val ok = EGL14.eglMakeCurrent(display, surface, surface, ctx)
        if (!ok && EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) {
            recoverFromContextLoss()
        }
        return ok
    }

    private fun recoverFromContextLoss() {
        scratchCache.clear()
        downsampleProgram = 0
        downsampleExternalProgram = 0
        upsampleProgram = 0
        blitExternalProgram = 0
        progressiveProgram = 0
        rampTexture = 0
        eglSurface = null
        eglContext = null
        eglDisplay = null
        eglConfig = null
        isInitialized = false
        contextGeneration++
    }

    private fun initShaders(): Boolean {
        downsampleProgram = createProgram(OpenGLBlurShaders.VERTEX_SHADER, OpenGLBlurShaders.DOWNSAMPLE_FRAGMENT_SHADER)
        upsampleProgram = createProgram(OpenGLBlurShaders.VERTEX_SHADER, OpenGLBlurShaders.UPSAMPLE_FRAGMENT_SHADER)
        downsampleExternalProgram = createProgram(
            OpenGLBlurShaders.VERTEX_SHADER,
            OpenGLBlurShaders.DOWNSAMPLE_EXTERNAL_FRAGMENT_SHADER,
        )
        blitExternalProgram = createProgram(OpenGLBlurShaders.VERTEX_SHADER, BLIT_EXTERNAL_FRAGMENT_SHADER)
        progressiveProgram = createProgram(OpenGLBlurShaders.VERTEX_SHADER, PROGRESSIVE_COMPOSITE_FRAGMENT_SHADER)

        if (downsampleProgram == 0 || upsampleProgram == 0 || downsampleExternalProgram == 0 ||
            blitExternalProgram == 0 || progressiveProgram == 0
        ) {
            return false
        }

        dsHalfPixelLoc = GLES20.glGetUniformLocation(downsampleProgram, "uHalfPixel")
        dsPositionLoc = GLES20.glGetAttribLocation(downsampleProgram, "aPosition")
        dsTexCoordLoc = GLES20.glGetAttribLocation(downsampleProgram, "aTexCoord")
        dsTextureLoc = GLES20.glGetUniformLocation(downsampleProgram, "uTexture")

        dsExtHalfPixelLoc = GLES20.glGetUniformLocation(downsampleExternalProgram, "uHalfPixel")
        dsExtPositionLoc = GLES20.glGetAttribLocation(downsampleExternalProgram, "aPosition")
        dsExtTexCoordLoc = GLES20.glGetAttribLocation(downsampleExternalProgram, "aTexCoord")
        dsExtTextureLoc = GLES20.glGetUniformLocation(downsampleExternalProgram, "uTexture")

        usHalfPixelLoc = GLES20.glGetUniformLocation(upsampleProgram, "uHalfPixel")
        usPositionLoc = GLES20.glGetAttribLocation(upsampleProgram, "aPosition")
        usTexCoordLoc = GLES20.glGetAttribLocation(upsampleProgram, "aTexCoord")
        usTextureLoc = GLES20.glGetUniformLocation(upsampleProgram, "uTexture")

        blitExtPositionLoc = GLES20.glGetAttribLocation(blitExternalProgram, "aPosition")
        blitExtTexCoordLoc = GLES20.glGetAttribLocation(blitExternalProgram, "aTexCoord")
        blitExtTextureLoc = GLES20.glGetUniformLocation(blitExternalProgram, "uTexture")

        progPositionLoc = GLES20.glGetAttribLocation(progressiveProgram, "aPosition")
        progTexCoordLoc = GLES20.glGetAttribLocation(progressiveProgram, "aTexCoord")
        progRampLoc = GLES20.glGetUniformLocation(progressiveProgram, "uRamp")
        for (k in 0..MAX_PYRAMID_LEVELS) {
            progLevelLocs[k] = GLES20.glGetUniformLocation(progressiveProgram, "uLevel$k")
        }
        progGradientTypeLoc = GLES20.glGetUniformLocation(progressiveProgram, "uGradientType")
        progSizeLoc = GLES20.glGetUniformLocation(progressiveProgram, "uSize")
        progStartLoc = GLES20.glGetUniformLocation(progressiveProgram, "uStart")
        progEndLoc = GLES20.glGetUniformLocation(progressiveProgram, "uEnd")
        progCenterLoc = GLES20.glGetUniformLocation(progressiveProgram, "uCenter")
        progRadiusPxLoc = GLES20.glGetUniformLocation(progressiveProgram, "uRadiusPx")
        progMaxSigmaLoc = GLES20.glGetUniformLocation(progressiveProgram, "uMaxSigma")
        progMaxLevelLoc = GLES20.glGetUniformLocation(progressiveProgram, "uMaxLevel")
        progBaseSigmaLoc = GLES20.glGetUniformLocation(progressiveProgram, "uBaseSigma")
        return true
    }

    private fun initRampTexture() {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        rampTexture = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rampTexture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            RAMP_WIDTH,
            1,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null,
        )
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val cache = programCache
        val cacheKey = if (canUseProgramBinary && cache != null) {
            OpenGLBlurProgramBinaryCache.deriveKey(glVendor, glRenderer, glVersion, vertexSource, fragmentSource)
        } else {
            null
        }
        if (cacheKey != null && cache != null) {
            val entry = cache.read(cacheKey)
            if (entry != null) {
                val program = GLES20.glCreateProgram()
                if (program != 0) {
                    val buf = ByteBuffer.allocateDirect(entry.bytes.size).order(ByteOrder.nativeOrder())
                    buf.put(entry.bytes).position(0)
                    GLES30.glProgramBinary(program, entry.format, buf, entry.bytes.size)
                    val status = IntArray(1)
                    GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
                    if (status[0] == GLES20.GL_TRUE) return program
                    GLES20.glDeleteProgram(program)
                }
            }
        }

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        if (vs == 0) return 0
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        if (fs == 0) {
            GLES20.glDeleteShader(vs)
            return 0
        }
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)

        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            Log.w(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
            GLES20.glDeleteProgram(program)
            return 0
        }

        if (cacheKey != null && cache != null) {
            val len = IntArray(1)
            GLES20.glGetProgramiv(program, GLES30.GL_PROGRAM_BINARY_LENGTH, len, 0)
            if (len[0] > 0) {
                val outLen = IntArray(1)
                val outFmt = IntArray(1)
                val buf = ByteBuffer.allocateDirect(len[0]).order(ByteOrder.nativeOrder())
                GLES30.glGetProgramBinary(program, len[0], outLen, 0, outFmt, 0, buf)
                if (outLen[0] > 0) {
                    val bytes = ByteArray(outLen[0])
                    buf.position(0)
                    buf.get(bytes)
                    cache.write(cacheKey, outFmt[0], bytes)
                }
            }
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            Log.w(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun releaseAll() {
        if (eglDisplay != null && eglContext != null && eglSurface != null && makeCurrentOn(eglSurface)) {
            scratchCache.values.forEach(ScratchPyramid::release)
            scratchCache.clear()
            if (rampTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(rampTexture), 0)
            if (downsampleProgram != 0) GLES20.glDeleteProgram(downsampleProgram)
            if (downsampleExternalProgram != 0) GLES20.glDeleteProgram(downsampleExternalProgram)
            if (upsampleProgram != 0) GLES20.glDeleteProgram(upsampleProgram)
            if (blitExternalProgram != 0) GLES20.glDeleteProgram(blitExternalProgram)
            if (progressiveProgram != 0) GLES20.glDeleteProgram(progressiveProgram)
        }
        scratchCache.clear()
        rampTexture = 0
        downsampleProgram = 0
        downsampleExternalProgram = 0
        upsampleProgram = 0
        blitExternalProgram = 0
        progressiveProgram = 0

        eglDisplay?.let { display ->
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            eglSurface?.let { EGL14.eglDestroySurface(display, it) }
            eglContext?.let { EGL14.eglDestroyContext(display, it) }
            EGL14.eglTerminate(display)
        }
        eglSurface = null
        eglContext = null
        eglDisplay = null
        eglConfig = null
        isInitialized = false
    }

    private object DropInBackground : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) drop()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = drop()

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        private fun drop() {
            BackdropRenderers.handler.post {
                if (activeSlots == 0) releaseAll() else trimScratchCache(maxEntries = 1)
            }
        }
    }

    private class ScratchPyramid(
        val downFbs: IntArray,
        val downTexs: IntArray,
    ) {
        var pyrFbs: IntArray? = null
            private set
        var pyrTexs: IntArray? = null
            private set

        fun allocateProgressive(width: Int, height: Int): Boolean {
            val count = MAX_PYRAMID_LEVELS + 1
            val fbs = IntArray(count)
            val texs = IntArray(count)
            // Level 0 reuses downTexs[0]; allocate compact smooth targets for levels 1..MAX_PYRAMID_LEVELS.
            val genFbs = IntArray(MAX_PYRAMID_LEVELS)
            val genTexs = IntArray(MAX_PYRAMID_LEVELS)
            GLES20.glGenFramebuffers(MAX_PYRAMID_LEVELS, genFbs, 0)
            GLES20.glGenTextures(MAX_PYRAMID_LEVELS, genTexs, 0)
            for (k in 1..MAX_PYRAMID_LEVELS) {
                val tw = (width shr (k - 1)).coerceAtLeast(1)
                val th = (height shr (k - 1)).coerceAtLeast(1)
                val fb = genFbs[k - 1]
                val tex = genTexs[k - 1]
                fbs[k] = fb
                texs[k] = tex
                if (!attachTexture(fb, tex, tw, th)) {
                    GLES20.glDeleteFramebuffers(MAX_PYRAMID_LEVELS, genFbs, 0)
                    GLES20.glDeleteTextures(MAX_PYRAMID_LEVELS, genTexs, 0)
                    return false
                }
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            pyrFbs = fbs
            pyrTexs = texs
            return true
        }

        fun release() {
            GLES20.glDeleteFramebuffers(downFbs.size, downFbs, 0)
            GLES20.glDeleteTextures(downTexs.size, downTexs, 0)
            pyrFbs?.let { fbs ->
                val slice = fbs.copyOfRange(1, fbs.size)
                GLES20.glDeleteFramebuffers(slice.size, slice, 0)
            }
            pyrTexs?.let { texs ->
                val slice = texs.copyOfRange(1, texs.size)
                GLES20.glDeleteTextures(slice.size, slice, 0)
            }
            pyrFbs = null
            pyrTexs = null
        }

        companion object {
            fun create(width: Int, height: Int, needProgressive: Boolean): ScratchPyramid? {
                val count = MAX_UNIFORM_ITERATIONS + 1
                val fbs = IntArray(count)
                val texs = IntArray(count)
                GLES20.glGenFramebuffers(count, fbs, 0)
                GLES20.glGenTextures(count, texs, 0)
                var w = width
                var h = height
                for (i in 0 until count) {
                    if (!attachTexture(fbs[i], texs[i], w, h)) {
                        GLES20.glDeleteFramebuffers(count, fbs, 0)
                        GLES20.glDeleteTextures(count, texs, 0)
                        return null
                    }
                    w = (w / 2).coerceAtLeast(1)
                    h = (h / 2).coerceAtLeast(1)
                }
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                val pyramid = ScratchPyramid(fbs, texs)
                if (needProgressive && !pyramid.allocateProgressive(width, height)) {
                    pyramid.release()
                    return null
                }
                return pyramid
            }

            private fun attachTexture(fb: Int, tex: Int, w: Int, h: Int): Boolean {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    GLES20.GL_RGBA,
                    w,
                    h,
                    0,
                    GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE,
                    null,
                )
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb)
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER,
                    GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D,
                    tex,
                    0,
                )
                return GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            }
        }
    }

    private val QUAD_VERTICES = floatArrayOf(
        -1f, -1f,
        1f, -1f,
        -1f, 1f,
        1f, 1f,
    )

    private val QUAD_TEX_COORDS = floatArrayOf(
        0f, 0f,
        1f, 0f,
        0f, 1f,
        1f, 1f,
    )

    private val QUAD_TEX_COORDS_FLIPPED = floatArrayOf(
        0f, 1f,
        1f, 1f,
        0f, 0f,
        1f, 0f,
    )

    private const val BLIT_EXTERNAL_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

    private const val PROGRESSIVE_COMPOSITE_FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D uRamp;
            uniform sampler2D uLevel0;
            uniform sampler2D uLevel1;
            uniform sampler2D uLevel2;
            uniform sampler2D uLevel3;
            uniform sampler2D uLevel4;
            uniform sampler2D uLevel5;
            uniform sampler2D uLevel6;
            uniform float uGradientType;
            uniform vec2 uSize;
            uniform vec2 uStart;
            uniform vec2 uEnd;
            uniform vec2 uCenter;
            uniform float uRadiusPx;
            uniform float uMaxSigma;
            uniform float uMaxLevel;
            uniform float uBaseSigma;
            varying vec2 vTexCoord;

            float gradientPosition() {
                vec2 p = vTexCoord * uSize;
                if (uGradientType < 0.5) {
                    vec2 s = uStart * uSize;
                    vec2 e = uEnd * uSize;
                    vec2 d = e - s;
                    float lenSq = dot(d, d);
                    if (lenSq < 1e-5) return 0.0;
                    return clamp(dot(p - s, d) / lenSq, 0.0, 1.0);
                } else {
                    vec2 c = uCenter * uSize;
                    return clamp(length(p - c) / max(uRadiusPx, 1e-4), 0.0, 1.0);
                }
            }

            vec4 sampleLevel(float l) {
                vec4 c0 = texture2D(uLevel0, vTexCoord);
                vec4 c1 = texture2D(uLevel1, vTexCoord);
                vec4 c2 = texture2D(uLevel2, vTexCoord);
                vec4 c3 = texture2D(uLevel3, vTexCoord);
                vec4 c4 = texture2D(uLevel4, vTexCoord);
                vec4 c5 = texture2D(uLevel5, vTexCoord);
                vec4 c6 = texture2D(uLevel6, vTexCoord);

                float lo = floor(l);
                float f = l - lo;
                vec4 a;
                vec4 b;
                if (lo < 0.5) {
                    a = c0; b = c1;
                } else if (lo < 1.5) {
                    a = c1; b = c2;
                } else if (lo < 2.5) {
                    a = c2; b = c3;
                } else if (lo < 3.5) {
                    a = c3; b = c4;
                } else if (lo < 4.5) {
                    a = c4; b = c5;
                } else {
                    a = c5; b = c6;
                }
                return mix(a, b, f);
            }

            void main() {
                float pos = gradientPosition();
                float rampU = (pos * 32.0 + 0.5) / 33.0;
                float intensity = texture2D(uRamp, vec2(rampU, 0.5)).r;
                float sigma = intensity * uMaxSigma;
                float level;
                if (sigma <= uBaseSigma) {
                    level = sigma / max(uBaseSigma, 1e-4);
                } else {
                    level = 1.0 + log2(sigma / uBaseSigma);
                }
                level = clamp(level, 0.0, uMaxLevel);
                gl_FragColor = sampleLevel(level);
            }
        """
}

/**
 * Per-modifier input/output surface pair bound to [LayerBlurGlEngine].
 *
 * Owns only its [SurfaceTexture] input and [ImageReader] output — no EGL context or scratch FBOs.
 * Everything except [post] is confined to [BackdropRenderers.handler]'s GL thread.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class LayerBlurSlot(private val context: Context) {
    private var contextGeneration = 0
    private var externalTexture = 0
    private var input: SurfaceTexture? = null
    private var output: ImageReader? = null
    private var windowSurface: EGLSurface? = null

    private class InputTarget(
        val surface: Surface,
        val width: Int,
        val height: Int,
        val downscale: Int,
    )

    var captureWidth = 0
        private set
    var captureHeight = 0
        private set
    var downscale = 1
        private set
    var hasInput = false
        private set

    @Volatile
    private var inputTarget: InputTarget? = null

    private val awaited = AtomicInteger()

    var onInput: (() -> Unit)? = null
    var onFailure: (() -> Unit)? = null

    /** UI thread: draws the source layer into the slot's hardware-accelerated input surface. */
    fun post(draw: (Canvas, Int, Int) -> Unit): Boolean {
        val target = inputTarget ?: return false
        if (target.width <= 0 || target.height <= 0) return false
        return try {
            val canvas = target.surface.lockHardwareCanvas()
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                draw(canvas, target.width, target.height)
            } finally {
                target.surface.unlockCanvasAndPost(canvas)
            }
            awaited.incrementAndGet()
            true
        } catch (e: Exception) {
            Log.w("LayerBlurSlot", "Capture post failed", e)
            false
        }
    }

    /** GL thread: ensures input/output buffers match [width]×[height] at [preferredDownscale]. */
    fun resize(width: Int, height: Int, preferredDownscale: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        if (!LayerBlurGlEngine.ensureReady(context)) return false
        val currentGen = LayerBlurGlEngine.contextGeneration
        if (input != null && contextGeneration != currentGen) {
            releaseSurfaces()
        }
        contextGeneration = currentGen

        val nextDownscale = preferredDownscale.coerceAtLeast(1)
        val nextW = ceil(width.toFloat() / nextDownscale).toInt().coerceAtLeast(1)
        val nextH = ceil(height.toFloat() / nextDownscale).toInt().coerceAtLeast(1)

        if (nextW == captureWidth && nextH == captureHeight && nextDownscale == downscale &&
            input != null && output != null && windowSurface != null
        ) {
            return true
        }

        if (externalTexture == 0) {
            externalTexture = LayerBlurGlEngine.createExternalTexture()
            if (externalTexture == 0) return false
        }
        val texture = input ?: SurfaceTexture(externalTexture).also { st ->
            input = st
            st.setOnFrameAvailableListener({ from -> if (from === input) onFrameAvailable() }, BackdropRenderers.handler)
        }
        texture.setDefaultBufferSize(nextW, nextH)

        val oldSurface = inputTarget?.surface
        inputTarget = null
        oldSurface?.release()
        val newSurface = Surface(texture)

        LayerBlurGlEngine.destroyWindowSurface(windowSurface)
        windowSurface = null
        output?.close()

        val reader = ImageReader.newInstance(
            nextW,
            nextH,
            PixelFormat.RGBA_8888,
            OUTPUT_BUFFERS,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val ws = LayerBlurGlEngine.createWindowSurface(reader.surface)
        if (ws == null) {
            newSurface.release()
            reader.close()
            return false
        }
        output = reader
        windowSurface = ws
        captureWidth = nextW
        captureHeight = nextH
        downscale = nextDownscale
        hasInput = false
        inputTarget = InputTarget(newSurface, nextW, nextH, nextDownscale)
        return true
    }

    private fun onFrameAvailable() {
        val texture = input ?: return
        awaited.decrementAndGet()
        val latched = try {
            if (LayerBlurGlEngine.ensureReady(context) && contextGeneration == LayerBlurGlEngine.contextGeneration) {
                traced("blur.layer.latch") { texture.updateTexImage() }
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w("LayerBlurSlot", "updateTexImage failed", e)
            false
        }
        if (!latched) {
            onFailure?.invoke()
            return
        }
        hasInput = true
        onInput?.invoke()
    }

    /** GL thread: blurs the latest latched input into a zero-copy hardware [BlurredFrame]. */
    fun render(sigmaScreenPx: Float, gradient: BlurGradientType?): BlurredFrame? {
        return try {
            if (!hasInput) return null
            if (!LayerBlurGlEngine.ensureReady(context) || contextGeneration != LayerBlurGlEngine.contextGeneration) {
                return null
            }
            val ws = windowSurface ?: return null
            val reader = output ?: return null
            val sigmaCap = sigmaScreenPx / downscale.toFloat()
            val ok = traced("blur.layer.gl") {
                if (gradient == null) {
                    LayerBlurGlEngine.renderUniform(
                        externalTexture = externalTexture,
                        captureWidth = captureWidth,
                        captureHeight = captureHeight,
                        windowSurface = ws,
                        outWidth = reader.width,
                        outHeight = reader.height,
                        sigmaCap = sigmaCap,
                    )
                } else {
                    LayerBlurGlEngine.renderProgressive(
                        externalTexture = externalTexture,
                        captureWidth = captureWidth,
                        captureHeight = captureHeight,
                        windowSurface = ws,
                        outWidth = reader.width,
                        outHeight = reader.height,
                        maxSigmaCap = sigmaCap,
                        gradient = gradient,
                    )
                }
            }
            if (!ok) return null
            val image = reader.acquireLatestImage() ?: return null
            val bitmap = image.hardwareBuffer?.use {
                Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB))
            }
            if (bitmap == null) {
                image.close()
                return null
            }
            BlurredFrame(bitmap, image)
        } catch (e: Exception) {
            Log.w("LayerBlurSlot", "Render failed", e)
            null
        }
    }

    private fun releaseSurfaces() {
        val oldSurface = inputTarget?.surface
        inputTarget = null
        oldSurface?.release()
        input?.release()
        input = null
        LayerBlurGlEngine.destroyWindowSurface(windowSurface)
        windowSurface = null
        output?.close()
        output = null
        LayerBlurGlEngine.deleteTexture(externalTexture)
        externalTexture = 0
        captureWidth = 0
        captureHeight = 0
        hasInput = false
    }

    fun release() {
        onInput = null
        onFailure = null
        releaseSurfaces()
        LayerBlurGlEngine.onSlotReleased()
    }

    private companion object {
        const val OUTPUT_BUFFERS = 4
    }
}
