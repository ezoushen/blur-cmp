package io.github.ezoushen.blur

/**
 * How what lies behind a blur gets to the GPU.
 *
 * - [SURFACE_TEXTURE]: API 26+ Surface.lockHardwareCanvas -> SurfaceTexture -> GL_TEXTURE_EXTERNAL_OES (zero copy)
 * - [LEGACY]: Software bitmap capture -> texImage2D (2 CPU-GPU crossings)
 * - [AUTO]: [SURFACE_TEXTURE] where the device can, else [LEGACY]
 */
internal enum class BlurPipelineStrategy {
    SURFACE_TEXTURE,
    LEGACY,
    AUTO
}
