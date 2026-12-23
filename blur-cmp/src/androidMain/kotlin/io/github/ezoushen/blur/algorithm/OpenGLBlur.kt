package io.github.ezoushen.blur.algorithm

import io.github.ezoushen.blur.util.traced
import android.content.Context
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.opengl.EGLExt
import androidx.opengl.EGLImageKHR
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import androidx.core.graphics.createBitmap
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

private data class BlurParams(
    val iterations: Int,
    val offset: Float,
)

/**
 * GPU-accelerated blur implementation using OpenGL ES 2.0 with Dual Kawase algorithm.
 *
 * The Dual Kawase algorithm is highly efficient for real-time blur:
 * - Uses only 4-8 texture samples per pass (vs 100+ for Gaussian)
 * - Leverages GPU's bilinear interpolation for free extra samples
 * - Achieves near-infinite blur radius with minimal cost (~6 passes total)
 *
 * **iOS Alignment:**
 * The `radius` parameter is designed to match iOS CAFilter/CIGaussianBlur's `inputRadius`,
 * which represents sigma (σ) - the standard deviation of the Gaussian distribution.
 * This provides consistent blur appearance across platforms.
 *
 * **Smooth Transitions:**
 * Uses logarithmic iteration calculation with continuous offset interpolation
 * to ensure perfectly smooth blur changes at any radius value.
 *
 * **Performance:** ~5-10× faster than RenderScript Gaussian blur.
 *
 * Supported API: 24+ (minSdk)
 * Max blur radius: Unlimited (controlled by iteration count)
 */
class OpenGLBlur @JvmOverloads constructor(
    /**
     * Optional application context. When provided, [OpenGLBlur] uses
     * [OpenGLBlurProgramBinaryCache] to skip `glCompileShader` /
     * `glLinkProgram` on subsequent process launches by loading a cached
     * program binary via `glProgramBinary`. The cache is silently
     * disabled when the context is null, when the device cannot create
     * an ES3 context (the program-binary API requires it), or when the
     * driver does not advertise `GL_OES_get_program_binary`.
     */
    private val appContext: Context? = null,
) : BlurAlgorithm {

    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var eglConfig: EGLConfig? = null
    private var windowSurface: EGLSurface? = null
    private var pendingSurface: android.view.Surface? = null
    private var surfaceWidth: Int = 0
    /**
     * True when [initEGL] succeeded with an ES3 context. Required for
     * the program-binary cache: `glGetProgramBinary` /
     * `glProgramBinary` are core ES3 entry points exposed only via the
     * `GLES30` Java binding.
     */
    private var isEs3: Boolean = false
    private var programCache: OpenGLBlurProgramBinaryCache? = null
    private var canUseProgramBinary: Boolean = false
    private var glVendor: String = ""
    private var glRenderer: String = ""
    private var glVersion: String = ""
    private var surfaceHeight: Int = 0

    private var downsampleProgram = 0
    private var downsampleExternalProgram = 0
    private var upsampleProgram = 0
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

    // EGLImage zero-copy input (API 29+)
    private var inputTexture = 0
    private var currentEglImage: EGLImageKHR? = null

    // External OES texture for SurfaceTexture input (API 26+)
    private var externalInputTexture = 0
    private var externalInputEnabled = false

    private var framebuffers: IntArray? = null
    private var textures: IntArray? = null

    private var outputBitmap: Bitmap? = null
    private var readPixelsBuffer: ByteBuffer? = null
    private var lastWidth = 0
    private var lastHeight = 0
    private var isInitialized = false

    /** Counts the EGL contexts so far. Textures and a SurfaceTexture attached to one die with it. */
    internal var contextGeneration = 0
        private set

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

    // Y-flipped texture coordinates for rendering to window surfaces (TextureView).
    // OpenGL FBOs use bottom-left origin; Android screen uses top-left origin.
    private val texCoordFlippedBuffer: FloatBuffer by lazy {
        ByteBuffer.allocateDirect(QUAD_TEX_COORDS_FLIPPED.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_TEX_COORDS_FLIPPED)
                position(0)
            }
    }

    override fun prepare(context: Context, width: Int, height: Int, radius: Float): Boolean {
        if (width <= 0 || height <= 0) return false

        try {
            if (!isInitialized) {
                if (!traced("blur.eglInit") { initEGL() }) return false
                if (!traced("blur.shaders") { initShaders() }) return false
                isInitialized = true
            }

            // Multiple stacked blur controllers share the UI thread but own
            // separate EGL contexts. Re-bind ours before SurfaceTexture
            // capture calls updateTexImage().
            if (!makeCurrent()) return false

            // Bind a pending output Surface whenever one is queued and not yet
            // bound. Runs every prepare() (not just first init) so that a
            // late-arriving Surface from TextureView re-attach is honored
            // without requiring a dimension change.
            val pending = pendingSurface
            if (pending != null && pending.isValid && windowSurface == null) {
                traced("blur.windowSurface") { createWindowSurface(pending) }
            }

            if (lastWidth != width || lastHeight != height) {
                releaseFramebuffers()
                if (!traced("blur.framebuffers ${width}x$height") { initFramebuffers(width, height) }) return false

                outputBitmap?.recycle()
                outputBitmap = if (pendingSurface == null) createBitmap(width, height) else createBitmap(1, 1)

                lastWidth = width
                lastHeight = height
            }

            return true
        } catch (e: Exception) {
            release()
            return false
        }
    }

    /** Blurs the external input into the output surface; [beforeSwap] runs once the last pass is submitted. */
    internal fun blurToSurface(radius: Float, outWidth: Int, outHeight: Int, beforeSwap: () -> Unit) {
        surfaceWidth = outWidth
        surfaceHeight = outHeight
        val fbs = framebuffers ?: return
        val texs = textures ?: return
        val params = calculateBlurParams(radius)
        val drawn = performBlurPasses(
            fbs, texs, params.iterations, params.offset,
            renderToWindowSurface = true,
            startTexture = externalInputTexture,
            useExternalInput = true,
        )
        if (!drawn) return
        try {
            beforeSwap()
            EGL14.eglSwapBuffers(eglDisplay, windowSurface)
        } finally {
            makeCurrentOn(eglSurface)
        }
    }

    override fun blur(input: Bitmap, radius: Float): Bitmap {
        val fullSize = hasOutputSurface() || outputBitmap?.run { width == lastWidth && height == lastHeight } == true
        if (!fullSize && outputBitmap != null) outputBitmap = createBitmap(lastWidth, lastHeight)
        val output = outputBitmap ?: return input
        val fbs = framebuffers ?: return input
        val texs = textures ?: return input

        if (radius <= 0 || !isInitialized) {
            if (hasOutputSurface()) {
                try {
                    if (!makeCurrentOn(windowSurface)) return output
                    GLES20.glClearColor(0f, 0f, 0f, 0f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    EGL14.eglSwapBuffers(eglDisplay, windowSurface)
                } finally {
                    makeCurrentOn(eglSurface)
                }
                return output
            }
            val pixels = IntArray(input.width * input.height)
            input.getPixels(pixels, 0, input.width, 0, 0, input.width, input.height)
            output.setPixels(pixels, 0, output.width, 0, 0, output.width, output.height)
            return output
        }

        try {
            if (!makeCurrent()) return input  // context lost; let next prepare() re-init

            val params = calculateBlurParams(radius)

            // Determine input source: zero-copy EGLImage, external OES, or legacy texImage2D
            val hasEglImageInput = inputTexture != 0 && currentEglImage != null
            val hasExternalInput =
                externalInputEnabled &&
                    externalInputTexture != 0 &&
                    downsampleExternalProgram != 0
            val startTexture: Int
            val useExternalInput: Boolean

            if (hasEglImageInput) {
                // Zero-copy path: inputTexture already has the content via EGLImage
                startTexture = inputTexture
                useExternalInput = false
            } else if (hasExternalInput) {
                // SurfaceTexture path: use external OES texture for first pass
                startTexture = externalInputTexture
                useExternalInput = true
            } else {
                // Legacy path: upload bitmap via texImage2D (CPU→GPU copy)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texs[0])
                android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, input, 0)
                startTexture = texs[0]
                useExternalInput = false
            }

            // Single blur pass — offset interpolation within each iteration level
            // provides smooth transitions without the artifacts from cross-level blending
            val useWindowSurface = hasOutputSurface()
            performBlurPasses(fbs, texs, params.iterations, params.offset,
                renderToWindowSurface = useWindowSurface,
                startTexture = startTexture,
                useExternalInput = useExternalInput)

            if (useWindowSurface) {
                try {
                    traced("blur.swap") { EGL14.eglSwapBuffers(eglDisplay, windowSurface) }
                } finally {
                    makeCurrentOn(eglSurface)
                }
                return output
            }

            // Fallback: glReadPixels
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbs[0])
            val bufferSize = lastWidth * lastHeight * 4
            var buffer = readPixelsBuffer
            if (buffer == null || buffer.capacity() < bufferSize) {
                buffer = ByteBuffer.allocateDirect(bufferSize).order(ByteOrder.nativeOrder())
                readPixelsBuffer = buffer
            }
            buffer.clear()
            GLES20.glReadPixels(0, 0, lastWidth, lastHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            buffer.rewind()
            output.copyPixelsFromBuffer(buffer)

            return output
        } catch (e: Exception) {
            return input
        }
    }

    /**
     * Performs the downsample and upsample blur passes.
     *
     * @param startTexture Texture to use as initial input (instead of texs[0])
     * @param useExternalInput If true, use downsampleExternalProgram and GL_TEXTURE_EXTERNAL_OES
     *                         for the first downsample pass, then switch to regular program
     * @return False when the window surface could not be bound, and nothing was drawn to it
     */
    private fun performBlurPasses(fbs: IntArray, texs: IntArray, iterations: Int, offset: Float,
                                  renderToWindowSurface: Boolean = false,
                                  startTexture: Int = 0,
                                  useExternalInput: Boolean = false): Boolean {
        var currentTexture = if (startTexture != 0) startTexture else texs[0]
        var currentWidth = lastWidth
        var currentHeight = lastHeight

        // Downsample passes
        for (i in 0 until iterations) {
            val targetWidth = (currentWidth / 2).coerceAtLeast(1)
            val targetHeight = (currentHeight / 2).coerceAtLeast(1)

            // First pass with external OES texture uses the external downsample program
            val isFirstExternalPass = i == 0 && useExternalInput && downsampleExternalProgram != 0
            val program = if (isFirstExternalPass) downsampleExternalProgram else downsampleProgram
            val textureTarget = if (isFirstExternalPass) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
            val halfPixelLoc = if (isFirstExternalPass) dsExtHalfPixelLoc else dsHalfPixelLoc
            val positionLoc = if (isFirstExternalPass) dsExtPositionLoc else dsPositionLoc
            val texCoordLoc = if (isFirstExternalPass) dsExtTexCoordLoc else dsTexCoordLoc
            val textureLoc = if (isFirstExternalPass) dsExtTextureLoc else dsTextureLoc

            GLES20.glUseProgram(program)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbs[i + 1])
            GLES20.glViewport(0, 0, targetWidth, targetHeight)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(textureTarget, currentTexture)

            GLES20.glUniform2f(halfPixelLoc, offset * 0.5f / currentWidth, offset * 0.5f / currentHeight)

            drawQuad(positionLoc, texCoordLoc, textureLoc)

            // Unbind external texture after first pass
            if (isFirstExternalPass) {
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            }

            currentTexture = texs[i + 1]
            currentWidth = targetWidth
            currentHeight = targetHeight
        }

        // Upsample passes
        GLES20.glUseProgram(upsampleProgram)
        for (i in iterations - 1 downTo 0) {
            val targetWidth = if (i == 0) lastWidth else (lastWidth shr i)
            val targetHeight = if (i == 0) lastHeight else (lastHeight shr i)

            if (i == 0 && renderToWindowSurface) {
                // Last pass: render directly to window surface's default FBO.
                // Viewport must match TextureView size so blur upscales to fill.
                if (!makeCurrentOn(windowSurface)) return false
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                val vw = if (surfaceWidth > 0) surfaceWidth else targetWidth
                val vh = if (surfaceHeight > 0) surfaceHeight else targetHeight
                GLES20.glViewport(0, 0, vw, vh)
            } else {
                val targetFb = if (i == 0) fbs[0] else fbs[i]
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFb)
                GLES20.glViewport(0, 0, targetWidth, targetHeight)
            }

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, currentTexture)

            GLES20.glUniform2f(usHalfPixelLoc, offset * 0.5f / currentWidth, offset * 0.5f / currentHeight)

            // Flip Y when rendering to window surface (OpenGL → Android Y-axis)
            drawQuad(
                usPositionLoc,
                usTexCoordLoc,
                usTextureLoc,
                flipY = i == 0 && renderToWindowSurface,
            )

            currentTexture = texs[if (i == 0) 0 else i]
            currentWidth = targetWidth
            currentHeight = targetHeight
        }
        return true
    }

    /**
     * Calculates blur parameters from radius using continuous logarithmic mapping
     * with smooth blending between iteration levels.
     *
     * The Dual Kawase algorithm naturally produces blur in power-of-2 steps (2, 4, 8, 16...).
     * To achieve perfectly smooth transitions at ANY radius value, we:
     *
     * 1. Calculate floating-point iterations: floatIter = log2(radius / BASE_SIGMA)
     * 2. Use floor(floatIter) as base iterations
     * 3. Use the fractional part as blend factor between current and next iteration level
     *
     * This guarantees smooth transitions because we literally blend between
     * the visual results of N iterations and N+1 iterations.
     *
     * @return BlurParams with iterations, offset, and blend factor
     */
    private fun calculateBlurParams(radius: Float): BlurParams {
        if (radius <= 0) return BlurParams(1, 1.0f)

        val normalizedRadius = (radius / BASE_SIGMA).coerceAtLeast(1.0f)
        val log2Radius = ln(normalizedRadius.toDouble()) / LN_2
        val baseIterations = floor(log2Radius).toInt().coerceIn(1, MAX_ITERATIONS)
        val iterationBase = 2.0.pow(baseIterations.toDouble()).toFloat()
        val offset = (normalizedRadius / iterationBase).coerceIn(MIN_OFFSET, MAX_OFFSET)

        return BlurParams(baseIterations, offset)
    }

    private fun initEGL(): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false

        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

        // Try ES3 first so the program-binary cache (GLES30
        // glGetProgramBinary / glProgramBinary) is reachable on devices
        // that support it. On failure fall back to ES2 — runtime path
        // still works, the per-launch shader cache is just unavailable.
        if (tryConfigureContext(es3 = true)) {
            isEs3 = true
        } else {
            if (!tryConfigureContext(es3 = false)) return false
            isEs3 = false
        }

        val surfaceAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE
        )
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, surfaceAttribs, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false

        if (!makeCurrent()) return false

        // Query device identity once we have a current context. Used as
        // part of the program-binary cache key so a binary produced by
        // one driver is not loaded under another.
        glVendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty()
        glRenderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
        glVersion = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
        val glExtensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        canUseProgramBinary = isEs3 &&
            glExtensions.contains("GL_OES_get_program_binary") &&
            appContext != null
        if (canUseProgramBinary) {
            // Lazy: only allocate the cache wrapper when we'll actually
            // use it. cacheDir touch is a fs call, fine on init thread.
            val ctx = appContext
            if (ctx != null) {
                programCache = OpenGLBlurProgramBinaryCache(ctx.cacheDir)
            } else {
                canUseProgramBinary = false
            }
        }

        return true
    }

    private fun tryConfigureContext(es3: Boolean): Boolean {
        val configAttribs = if (es3) {
            OpenGLBlurShaders.EGL_CONFIG_ATTRIBS_ES3
        } else {
            OpenGLBlurShaders.EGL_CONFIG_ATTRIBS_ES2
        }
        val ctxAttribs = if (es3) {
            OpenGLBlurShaders.EGL_CONTEXT_ATTRIBS_ES3
        } else {
            OpenGLBlurShaders.EGL_CONTEXT_ATTRIBS_ES2
        }

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(
                eglDisplay,
                configAttribs,
                0,
                configs,
                0,
                1,
                numConfigs,
                0,
            )
        ) return false
        val config = configs[0] ?: return false

        val ctx = EGL14.eglCreateContext(
            eglDisplay,
            config,
            EGL14.EGL_NO_CONTEXT,
            ctxAttribs,
            0,
        )
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) return false

        eglConfig = config
        eglContext = ctx
        contextGeneration++
        return true
    }

    private fun makeCurrent(): Boolean {
        return makeCurrentOn(eglSurface)
    }

    /**
     * eglMakeCurrent with EGL_CONTEXT_LOST detection.
     *
     * The OS may reset the GPU context across Activity background→resume
     * (low-memory eviction, driver reset, display power transitions). When
     * that happens eglMakeCurrent returns EGL_FALSE with eglGetError() ==
     * EGL_CONTEXT_LOST. All shaders, textures, FBOs and the EGL context
     * itself become invalid. Without recovery the next blur draw runs
     * against zombie state and produces no visible output.
     *
     * On loss we mark every GL handle stale (not freed — handles point at
     * dead driver objects) and clear `isInitialized` so the next prepare()
     * runs initEGL/initShaders/initFramebuffers fresh. The pending output
     * Surface is preserved across recovery so the new EGL surface rebinds
     * automatically.
     */
    private fun makeCurrentOn(surface: EGLSurface?): Boolean {
        val display = eglDisplay ?: return false
        val ctx = eglContext ?: return false
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) return false
        val ok = EGL14.eglMakeCurrent(display, surface, surface, ctx)
        if (!ok) {
            val err = EGL14.eglGetError()
            if (err == EGL14.EGL_CONTEXT_LOST) {
                recoverFromContextLoss()
            }
        }
        return ok
    }

    private fun recoverFromContextLoss() {
        // Preserve output Surface metadata; everything else is dead.
        val savedPending = pendingSurface
        val sw = surfaceWidth
        val sh = surfaceHeight

        framebuffers = null
        textures = null
        inputTexture = 0
        externalInputTexture = 0
        currentEglImage = null
        downsampleProgram = 0
        downsampleExternalProgram = 0
        upsampleProgram = 0

        // EGL handles point at dead driver state. Do not call eglDestroy*
        // — driver may already have torn them down. Just drop references.
        windowSurface = null
        eglSurface = null
        eglContext = null
        eglDisplay = null
        eglConfig = null

        outputBitmap?.recycle()
        outputBitmap = null

        isInitialized = false
        lastWidth = 0
        lastHeight = 0

        pendingSurface = savedPending
        surfaceWidth = sw
        surfaceHeight = sh
    }

    /**
     * Sets the output Surface for direct rendering. When set, the final blur
     * pass renders to this Surface via eglSwapBuffers instead of glReadPixels.
     */
    fun setSurface(surface: android.view.Surface?, width: Int = 0, height: Int = 0) {
        if (pendingSurface === surface) return
        // Destroy old window surface
        val display = eglDisplay
        val ws = windowSurface
        if (display != null && ws != null && ws != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, ws)
        }
        windowSurface = null
        pendingSurface = surface
        surfaceWidth = width
        surfaceHeight = height
        // Create immediately if EGL is ready
        if (isInitialized && surface != null && surface.isValid) {
            createWindowSurface(surface)
        }
    }

    private fun createWindowSurface(surface: android.view.Surface) {
        val display = eglDisplay ?: return
        val config = eglConfig ?: return
        val attribs = intArrayOf(EGL14.EGL_NONE)
        windowSurface = EGL14.eglCreateWindowSurface(display, config, surface, attribs, 0)
    }

    fun hasOutputSurface(): Boolean =
        windowSurface != null && windowSurface != EGL14.EGL_NO_SURFACE

    /**
     * Imports a HardwareBuffer as a GL texture via EGLImage (zero-copy, API 29+).
     * Returns true if the import succeeded.
     *
     * Adreno workaround: destroy the old EGLImage BEFORE any texture operations.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun setInputFromHardwareBuffer(hwBuffer: HardwareBuffer): Boolean {
        val display = eglDisplay ?: return false

        // Adreno workaround: destroy old EGLImage BEFORE texture operations
        destroyCurrentEglImage()

        try {
            val image = EGLExt.eglCreateImageFromHardwareBuffer(display, hwBuffer)
                ?: return false

            // Allocate inputTexture if needed
            if (inputTexture == 0) {
                val texArray = IntArray(1)
                GLES20.glGenTextures(1, texArray, 0)
                inputTexture = texArray[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
            }

            EGLExt.glEGLImageTargetTexture2DOES(GLES20.GL_TEXTURE_2D, image)
            currentEglImage = image

            return true
        } catch (e: Exception) {
            return false
        }
    }

    /**
     * Destroys the current EGLImage if one exists.
     */
    private fun destroyCurrentEglImage() {
        val image = currentEglImage ?: return
        val display = eglDisplay ?: return
        try {
            EGLExt.eglDestroyImageKHR(display, image)
        } catch (_: Exception) {
            // Ignore errors during cleanup
        }
        currentEglImage = null
    }

    /**
     * Checks if the GL driver supports EGL_OES_EGL_image extension.
     * Must be called after EGL initialization (on GL thread).
     */
    fun hasEglImageSupport(): Boolean {
        if (!isInitialized) return false
        val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: return false
        return extensions.contains("GL_OES_EGL_image")
    }

    /**
     * Checks if the GL driver supports GL_OES_EGL_image_external extension.
     * Must be called after EGL initialization (on GL thread).
     */
    fun hasExternalOesSupport(): Boolean {
        if (!isInitialized) return false
        val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: return false
        return extensions.contains("GL_OES_EGL_image_external")
    }

    /**
     * True when this algorithm instance is fully ready to consume an
     * external OES texture (SurfaceTexture-backed input). Requires both
     * driver-level extension support and a successfully linked
     * `downsampleExternalProgram`. Used by `BlurController.resolveStrategy`
     * to decide whether the SURFACE_TEXTURE pipeline is safe to engage.
     */
    fun supportsExternalInput(): Boolean {
        return isInitialized &&
            downsampleExternalProgram != 0 &&
            hasExternalOesSupport()
    }

    /**
     * Creates and returns a GL_TEXTURE_EXTERNAL_OES texture for use with SurfaceTexture.
     * Returns the texture ID, or 0 if external OES is not supported.
     */
    fun getExternalInputTextureId(): Int {
        if (externalInputTexture != 0) return externalInputTexture

        val texArray = IntArray(1)
        GLES20.glGenTextures(1, texArray, 0)
        externalInputTexture = texArray[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalInputTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return externalInputTexture
    }

    fun setExternalInputEnabled(enabled: Boolean) {
        externalInputEnabled = enabled
    }

    private fun initShaders(): Boolean {
        downsampleProgram = createProgram(
            OpenGLBlurShaders.VERTEX_SHADER,
            OpenGLBlurShaders.DOWNSAMPLE_FRAGMENT_SHADER,
        )
        if (downsampleProgram == 0) return false

        upsampleProgram = createProgram(
            OpenGLBlurShaders.VERTEX_SHADER,
            OpenGLBlurShaders.UPSAMPLE_FRAGMENT_SHADER,
        )
        if (upsampleProgram == 0) return false

        // External OES downsample shader — allow failure if extension not supported
        downsampleExternalProgram = createProgram(
            OpenGLBlurShaders.VERTEX_SHADER,
            OpenGLBlurShaders.DOWNSAMPLE_EXTERNAL_FRAGMENT_SHADER,
        )

        dsHalfPixelLoc = GLES20.glGetUniformLocation(downsampleProgram, "uHalfPixel")
        dsPositionLoc = GLES20.glGetAttribLocation(downsampleProgram, "aPosition")
        dsTexCoordLoc = GLES20.glGetAttribLocation(downsampleProgram, "aTexCoord")
        dsTextureLoc = GLES20.glGetUniformLocation(downsampleProgram, "uTexture")

        usHalfPixelLoc = GLES20.glGetUniformLocation(upsampleProgram, "uHalfPixel")
        usPositionLoc = GLES20.glGetAttribLocation(upsampleProgram, "aPosition")
        usTexCoordLoc = GLES20.glGetAttribLocation(upsampleProgram, "aTexCoord")
        usTextureLoc = GLES20.glGetUniformLocation(upsampleProgram, "uTexture")

        if (downsampleExternalProgram != 0) {
            dsExtHalfPixelLoc = GLES20.glGetUniformLocation(downsampleExternalProgram, "uHalfPixel")
            dsExtPositionLoc = GLES20.glGetAttribLocation(downsampleExternalProgram, "aPosition")
            dsExtTexCoordLoc = GLES20.glGetAttribLocation(downsampleExternalProgram, "aTexCoord")
            dsExtTextureLoc = GLES20.glGetUniformLocation(downsampleExternalProgram, "uTexture")
        }

        return true
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        // Fast path: try to load a cached program binary produced by a
        // previous process launch with the same driver and source
        // strings. On any failure (cache miss, schema mismatch, driver
        // refusal) fall through to the cold compile + link path and
        // store a fresh binary at the end.
        val cache = programCache
        val cacheKey = if (canUseProgramBinary && cache != null) {
            OpenGLBlurProgramBinaryCache.deriveKey(
                glVendor = glVendor,
                glRenderer = glRenderer,
                glVersion = glVersion,
                vertexSource = vertexSource,
                fragmentSource = fragmentSource,
            )
        } else {
            null
        }

        if (cacheKey != null && cache != null) {
            val entry = cache.read(cacheKey)
            if (entry != null) {
                val program = GLES20.glCreateProgram()
                if (program != 0) {
                    val buf = ByteBuffer.allocateDirect(entry.bytes.size)
                        .order(ByteOrder.nativeOrder())
                    buf.put(entry.bytes).position(0)
                    try {
                        GLES30.glProgramBinary(program, entry.format, buf, entry.bytes.size)
                    } catch (_: Throwable) {
                        // Swallow; fall through to compile path below.
                    }
                    val linkStatus = IntArray(1)
                    GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
                    if (linkStatus[0] != 0) return program
                    GLES20.glDeleteProgram(program)
                }
            }
        }

        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        if (vertexShader == 0) return 0

        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        if (fragmentShader == 0) return 0

        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)

        // Hint that we plan to retrieve the binary. Must be set BEFORE
        // glLinkProgram, otherwise glGetProgramBinary may return zero
        // length on some drivers.
        if (cacheKey != null) {
            try {
                GLES30.glProgramParameteri(
                    program,
                    GLES30.GL_PROGRAM_BINARY_RETRIEVABLE_HINT,
                    GLES20.GL_TRUE,
                )
            } catch (_: Throwable) {
                // Older devices: ignore; cache write below will simply
                // see length=0 and skip.
            }
        }

        GLES20.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            GLES20.glDeleteProgram(program)
            return 0
        }

        // Persist the freshly-linked binary for the next process launch.
        // Best-effort: any failure is logged inside the cache.
        if (cacheKey != null && cache != null) {
            saveProgramBinary(program, cache, cacheKey)
        }

        return program
    }

    private fun saveProgramBinary(
        program: Int,
        cache: OpenGLBlurProgramBinaryCache,
        cacheKey: String,
    ) {
        try {
            val length = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_PROGRAM_BINARY_LENGTH, length, 0)
            val n = length[0]
            if (n <= 0) return
            val buf = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder())
            val outLen = IntArray(1)
            val outFormat = IntArray(1)
            GLES30.glGetProgramBinary(program, n, outLen, 0, outFormat, 0, buf)
            val written = outLen[0]
            if (written <= 0) return
            val bytes = ByteArray(written)
            buf.position(0)
            buf.get(bytes, 0, written)
            cache.write(cacheKey, outFormat[0], bytes)
        } catch (_: Throwable) {
            // Caching is best-effort; runtime path is unaffected.
        }
    }

    private fun loadShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)

        val compileStatus = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }

        return shader
    }

    private fun initFramebuffers(width: Int, height: Int): Boolean {
        val count = MAX_ITERATIONS + 1
        framebuffers = IntArray(count)
        textures = IntArray(count)

        GLES20.glGenFramebuffers(count, framebuffers, 0)
        GLES20.glGenTextures(count, textures, 0)

        var w = width
        var h = height

        for (i in 0 until count) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures!![i])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffers!![i])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, textures!![i], 0
            )

            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return true
    }

    private fun drawQuad(
        positionLoc: Int,
        texCoordLoc: Int,
        textureLoc: Int,
        flipY: Boolean = false,
    ) {
        GLES20.glUniform1i(textureLoc, 0)

        GLES20.glEnableVertexAttribArray(positionLoc)
        GLES20.glVertexAttribPointer(positionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        val texBuf = if (flipY) texCoordFlippedBuffer else texCoordBuffer
        GLES20.glEnableVertexAttribArray(texCoordLoc)
        GLES20.glVertexAttribPointer(texCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(positionLoc)
        GLES20.glDisableVertexAttribArray(texCoordLoc)
    }

    private fun releaseFramebuffers() {
        framebuffers?.let { GLES20.glDeleteFramebuffers(it.size, it, 0) }
        textures?.let { GLES20.glDeleteTextures(it.size, it, 0) }
        framebuffers = null
        textures = null

    }

    override fun release() {
        if (isInitialized) {
            makeCurrent()

            // Destroy EGLImage before texture deletion (Adreno workaround)
            destroyCurrentEglImage()

            releaseFramebuffers()

            // Delete zero-copy input textures
            if (inputTexture != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(inputTexture), 0)
                inputTexture = 0
            }
            if (externalInputTexture != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(externalInputTexture), 0)
                externalInputTexture = 0
            }

            if (downsampleProgram != 0) {
                GLES20.glDeleteProgram(downsampleProgram)
                downsampleProgram = 0
            }
            if (downsampleExternalProgram != 0) {
                GLES20.glDeleteProgram(downsampleExternalProgram)
                downsampleExternalProgram = 0
            }
            if (upsampleProgram != 0) {
                GLES20.glDeleteProgram(upsampleProgram)
                upsampleProgram = 0
            }
        }

        val ws = windowSurface
        if (ws != null && ws != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, ws)
        }
        windowSurface = null
        pendingSurface = null

        eglSurface?.let {
            EGL14.eglDestroySurface(eglDisplay, it)
        }
        eglContext?.let {
            EGL14.eglDestroyContext(eglDisplay, it)
        }
        eglDisplay?.let {
            EGL14.eglTerminate(it)
        }

        eglSurface = null
        eglContext = null
        eglDisplay = null
        eglConfig = null

        outputBitmap?.recycle()
        outputBitmap = null
        readPixelsBuffer = null

        lastWidth = 0
        lastHeight = 0
        isInitialized = false
    }

    override fun canModifyBitmap(): Boolean = false

    override fun getSupportedBitmapConfig(): Bitmap.Config = Bitmap.Config.ARGB_8888

    override fun isAvailable(): Boolean = true

    override fun getName(): String = "OpenGL Dual Kawase"

    companion object {
        private const val MAX_ITERATIONS = 8

        // ln(2) for log2 calculation
        private const val LN_2 = 0.693147180559945

        /**
         * Base sigma value - the effective blur for 1 iteration with offset 1.0.
         * This is calibrated to approximate iOS CIGaussianBlur/CAFilter behavior.
         *
         * iOS CIGaussianBlur inputRadius = sigma (standard deviation of Gaussian).
         * With BASE_SIGMA = 1.0, our radius parameter directly matches iOS inputRadius.
         */
        private const val BASE_SIGMA = 1.0f

        /**
         * Minimum offset value. Below this, blur effect becomes too weak.
         */
        private const val MIN_OFFSET = 0.5f

        /**
         * Maximum offset value. Above this, visual artifacts may appear.
         * Set to 2.0 to allow smooth transition to next iteration level.
         */
        private const val MAX_OFFSET = 2.0f

        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )

        private val QUAD_TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        // Y-flipped for window surface rendering (OpenGL → Android screen Y-axis)
        private val QUAD_TEX_COORDS_FLIPPED = floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )

    }
}
