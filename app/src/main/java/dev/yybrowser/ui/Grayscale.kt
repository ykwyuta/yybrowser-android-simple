package dev.yybrowser.ui

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.os.Looper
import android.os.MessageQueue
import android.view.View
import android.view.Window
import android.view.inspector.WindowInspector
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import dev.yybrowser.data.Settings
import java.util.Collections
import java.util.WeakHashMap

/**
 * アプリの画面から色を抜く。設定により、白と黒も入れ替える。
 *
 * ダイアログ・メニュー・ページの選択欄・文字を選ぶつまみは別のウィンドウで出るので、アプリのウィンドウすべてに掛ける。
 * WebView が自分で出すものは出たことを知る手段がないので、メインスレッドの手が空くたびに、新しいものがないか見る。
 */
object Grayscale : MessageQueue.IdleHandler {
    private val plain = paint(invert = false)
    private val negative = paint(invert = true)
    private val gray = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    private var on = false

    /** 白と黒を入れ替えて見せているか */
    var inverted by mutableStateOf(false)
        private set

    private fun paint(invert: Boolean) = Paint().apply {
        val m = ColorMatrix().apply { setSaturation(0f) }
        if (invert) m.postConcat(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
        colorFilter = ColorMatrixColorFilter(m)
    }

    /** 設定のとおりに見せる */
    fun apply(s: Settings) {
        val invert = s.grayscale && s.grayscaleInvert
        if (on == s.grayscale && inverted == invert) return
        val queue = Looper.getMainLooper().queue
        queue.removeIdleHandler(this)
        on = s.grayscale
        inverted = invert
        if (!on) gray.forEach { it.setLayerType(View.LAYER_TYPE_NONE, null) }
        gray.clear()
        if (on) {
            WindowInspector.getGlobalWindowViews().forEach(::cover)
            queue.addIdleHandler(this)
        }
    }

    /** ウィンドウ 1 つに掛ける。出る前に呼べば、最初から色が出ない */
    fun cover(root: View) {
        if (on && gray.add(root)) root.setLayerType(View.LAYER_TYPE_HARDWARE, if (inverted) negative else plain)
    }

    override fun queueIdle(): Boolean {
        WindowInspector.getGlobalWindowViews().forEach(::cover)
        return true
    }
}

/** 時計などの印は Android が上に描き、反転できない。見えている背景に合わせて濃淡を選ぶ */
@Composable
internal fun BarIcons(window: Window?) {
    val light = isSystemInDarkTheme() == Grayscale.inverted
    LaunchedEffect(light) {
        window?.let {
            WindowCompat.getInsetsController(it, it.decorView).run {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
    }
}
