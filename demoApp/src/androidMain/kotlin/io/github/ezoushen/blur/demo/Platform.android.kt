package io.github.ezoushen.blur.demo

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView

actual val nativeViews = listOf("TextView", "TextureView", "SurfaceView")

actual val blursBesideNativeViews = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
actual fun NativeView(kind: String, colour: Color, modifier: Modifier) = AndroidView(
    factory = { context ->
        fun draw(canvas: Canvas) {
            val density = context.resources.displayMetrics.density
            canvas.drawColor(colour.toArgb())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colour.onIt.toArgb()
                textSize = 22 * density
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(kind, canvas.width / 2f, canvas.height / 2f + 8 * density, paint)
        }
        when (kind) {
            "TextView" -> TextView(context).apply {
                text = kind
                textSize = 22f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(colour.onIt.toArgb())
                setBackgroundColor(colour.toArgb())
            }
            "TextureView" -> TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        val surface = Surface(texture)
                        val canvas = surface.lockCanvas(null)
                        draw(canvas)
                        surface.unlockCanvasAndPost(canvas)
                        surface.release()
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
            else -> SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        val canvas = holder.lockCanvas() ?: return
                        draw(canvas)
                        holder.unlockCanvasAndPost(canvas)
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                })
            }
        }
    },
    modifier = modifier,
)

actual val canFreezeOverlays = true

@Composable
actual fun PlatformBack(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)
