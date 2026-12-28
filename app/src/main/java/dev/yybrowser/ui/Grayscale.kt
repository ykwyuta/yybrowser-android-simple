package dev.yybrowser.ui

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.os.Looper
import android.os.MessageQueue
import android.view.View
import android.view.inspector.WindowInspector
import java.util.Collections
import java.util.WeakHashMap

/**
 * アプリの画面から色を抜く。
 *
 * ダイアログ・メニュー・ページの選択欄・文字を選ぶつまみは別のウィンドウで出るので、アプリのウィンドウすべてに掛ける。
 * WebView が自分で出すものは出たことを知る手段がないので、メインスレッドの手が空くたびに、新しいものがないか見る。
 */
object Grayscale : MessageQueue.IdleHandler {
    private val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
    private val gray = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    var on = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                WindowInspector.getGlobalWindowViews().forEach(::cover)
                Looper.getMainLooper().queue.addIdleHandler(this)
            } else {
                Looper.getMainLooper().queue.removeIdleHandler(this)
                gray.forEach { it.setLayerType(View.LAYER_TYPE_NONE, null) }
                gray.clear()
            }
        }

    /** ウィンドウ 1 つに掛ける。出る前に呼べば、最初から色が出ない */
    fun cover(root: View) {
        if (on && gray.add(root)) root.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    override fun queueIdle(): Boolean {
        WindowInspector.getGlobalWindowViews().forEach(::cover)
        return true
    }
}
