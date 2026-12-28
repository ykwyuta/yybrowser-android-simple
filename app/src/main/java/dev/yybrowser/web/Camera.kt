package dev.yybrowser.web

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.util.Log
import android.view.View
import dev.yybrowser.data.Cells
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ページの、いま見えている範囲の写し。
 *
 * 画面から写すのではなく、ページだけを別の描画先に描く。グレースケールの加工も、上に重なったメニューや
 * ダイアログも入らない。動画や WebGL も写るよう、GPU で描く。
 */
object Camera {
    suspend fun take(view: View): Bitmap = draw(view, view.width, view.height)

    /** 変わったかを見るための、粗い写し */
    suspend fun cells(view: View): Cells {
        val height = (view.height.toFloat() * Cells.WIDTH / view.width).roundToInt().coerceAtLeast(Cells.EDGE)
        // 細い文字がつぶれないよう、倍の大きさで写してから縮める
        val large = draw(view, Cells.WIDTH * 2, height * 2)
        return withContext(Dispatchers.Default) {
            val small = Bitmap.createScaledBitmap(large, Cells.WIDTH, height, true)
            large.recycle()
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            small.recycle()
            Cells(pixels)
        }
    }

    private suspend fun draw(view: View, width: Int, height: Int): Bitmap {
        if (width <= 0 || height <= 0) throw IOException("ページが表示されていません")
        return try {
            onGpu(view, width, height)
        } catch (e: RuntimeException) {
            Log.w("yybrowser", "GPU で写せません", e)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { paint(view, Canvas(it), width, height) }
        }
    }

    private suspend fun onGpu(view: View, width: Int, height: Int): Bitmap {
        val usage = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1, usage).use { reader ->
            val node = RenderNode("shot").apply { setPosition(0, 0, width, height) }
            try {
                paint(view, node.beginRecording(width, height), width, height)
            } finally {
                node.endRecording()
            }
            val renderer = HardwareRenderer()
            try {
                renderer.setSurface(reader.surface)
                renderer.setContentRoot(node)
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                val image = checkNotNull(reader.acquireNextImage()) { "描いたものを受け取れません" }
                return image.use {
                    withContext(Dispatchers.Default) {
                        checkNotNull(image.hardwareBuffer).use { buffer ->
                            val shot = checkNotNull(Bitmap.wrapHardwareBuffer(buffer, null))
                            checkNotNull(shot.copy(Bitmap.Config.ARGB_8888, false)).also { shot.recycle() }
                        }
                    }
                }
            } finally {
                renderer.destroy()
                node.discardDisplayList()
            }
        }
    }

    private fun paint(view: View, canvas: Canvas, width: Int, height: Int) {
        canvas.drawColor(Color.WHITE)
        canvas.scale(width.toFloat() / view.width, height.toFloat() / view.height)
        canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
        view.draw(canvas)
    }
}
