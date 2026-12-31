package dev.yybrowser.images

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 切り取る枠。元の画像のピクセルで表す。 */
data class Frame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    /**
     * 枠をつまんで動かした後の枠。[x]・[y] は -1 が左・上、1 が右・下、0 はその向きの辺をつまんでいない
     * （両方 0 なら全体を動かす）。画像の外には出ず、[least] より小さくしない。
     */
    fun drag(x: Int, y: Int, dx: Float, dy: Float, w: Float, h: Float, least: Float): Frame {
        if (x == 0 && y == 0) return at(left + dx, top + dy, w, h)
        val (mw, mh) = min(least, width) to min(least, height)
        return Frame(
            if (x < 0) (left + dx).coerceIn(0f, right - mw) else left,
            if (y < 0) (top + dy).coerceIn(0f, bottom - mh) else top,
            if (x > 0) (right + dx).coerceIn(left + mw, w) else right,
            if (y > 0) (bottom + dy).coerceIn(top + mh, h) else bottom,
        )
    }

    /** 比率を保って画像を [by] 倍に拡大する（枠に入る範囲は狭くなる）。([x], [y]) の所は動かさない。 */
    fun zoom(by: Float, x: Float, y: Float, w: Float, h: Float): Frame {
        val ratio = width / height
        val most = min(w, h * ratio)
        val nw = (width / by).coerceIn(most / MAX_ZOOM, most)
        val k = nw / width
        val (l, t) = x - (x - left) * k to y - (y - top) * k
        return Frame(l, t, l + nw, t + nw / ratio).at(l, t, w, h)
    }

    /** 大きさを変えずに、画像の中に収まるように置く */
    fun at(l: Float, t: Float, w: Float, h: Float): Frame {
        val (nl, nt) = l.coerceIn(0f, max(0f, w - width)) to t.coerceIn(0f, max(0f, h - height))
        return Frame(nl, nt, nl + width, nt + height)
    }

    /** 画像の中に収まる、1 ピクセル以上の範囲。端数を丸めても、[ratio] があればその比に合わせる。 */
    fun pixels(w: Int, h: Int, ratio: Float?): Area {
        val nw = width.roundToInt().coerceIn(1, w)
        val nh = (if (ratio == null) height else nw / ratio).roundToInt().coerceIn(1, h)
        return Area(left.roundToInt().coerceIn(0, w - nw), top.roundToInt().coerceIn(0, h - nh), nw, nh)
    }

    companion object {
        /** 画像全体が枠を覆う大きさを 1 としたときの、拡大の上限 */
        const val MAX_ZOOM = 10f

        /** 画像の中央に置ける、いちばん大きな枠 */
        fun largest(w: Float, h: Float, ratio: Float?): Frame {
            val nw = if (ratio == null) w else min(w, h * ratio)
            val nh = if (ratio == null) h else nw / ratio
            return Frame((w - nw) / 2, (h - nh) / 2, (w + nw) / 2, (h + nh) / 2)
        }

        /** 押した所 [v] が、[low] から [high] の辺のどちらに近いか（-1・1）。間なら 0、離れていれば null。 */
        fun side(v: Float, low: Float, high: Float, reach: Float): Int? {
            // 枠が小さくても、中を押して動かせるようにする
            val inner = min(reach, (high - low) / 4)
            return when {
                v < low - reach || v > high + reach -> null
                v < low + inner -> -1
                v > high - inner -> 1
                else -> 0
            }
        }
    }
}

/** 切り取る範囲（ピクセル） */
data class Area(val x: Int, val y: Int, val width: Int, val height: Int)

object Crop {
    /** 入力された縦横比（幅÷高さ）。数字でないか、極端なものは null */
    fun ratio(width: String, height: String): Float? {
        val (w, h) = (width.toFloatOrNull() ?: return null) to (height.toFloatOrNull() ?: return null)
        return (w / h).takeIf { w > 0 && h > 0 && it in 0.05f..20f }
    }

    /** 切り取った画像の名前。何度切り取っても、しるしは 1 つだけにする */
    fun name(original: String): String {
        val dot = original.lastIndexOf('.').takeIf { it > 0 } ?: original.length
        return original.substring(0, dot).removeSuffix(MARK) + MARK + original.substring(dot)
    }

    /** 元の画像 [bytes] から [area] の範囲を切り取り、新しい画像にする。[bytes] は変えない。 */
    fun cut(name: String, mime: String, bytes: ByteArray, area: Area): Picture {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.crop = Rect(area.x, area.y, area.x + area.width, area.y + area.height)
        }
        val format = when (mime) {
            "image/jpeg" -> Bitmap.CompressFormat.JPEG
            "image/webp" -> if (lossless(bytes)) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
            // 端末が書き出せない形式。透けていなければ JPEG にする
            "image/avif", "image/heif" -> if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            else -> Bitmap.CompressFormat.PNG
        }
        val out = ByteArrayOutputStream()
        val done = bitmap.compress(format, if (format == Bitmap.CompressFormat.WEBP_LOSSLESS) 50 else QUALITY, out)
        bitmap.recycle()
        if (!done) throw IOException("画像を作れません")
        return Picture.named(name(name), out.toByteArray())
    }

    /** 劣化なしの WebP か（先頭のかたまりの種類で見る） */
    private fun lossless(b: ByteArray) = b.size > 16 && String(b, 12, 4, Charsets.ISO_8859_1) == "VP8L"

    private const val MARK = "_trim"
    private const val QUALITY = 95
}
