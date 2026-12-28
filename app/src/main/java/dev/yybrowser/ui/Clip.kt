package dev.yybrowser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock

/** パスワードのコピー。1 分たったら消す。 */
class Clip(context: Context) {
    private val board = context.getSystemService(ClipboardManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var until = 0L

    fun copySecret(text: String) {
        val clip = ClipData.newPlainText(LABEL, text)
        // キーボードやコピーの通知に中身を出さない（Android 13 から）
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        board.setPrimaryClip(clip)
        until = SystemClock.elapsedRealtime() + CLEAR_AFTER_MS
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(::sweep, CLEAR_AFTER_MS + 100)
    }

    /** 画面に戻ったときにも呼ぶ。裏に回っている間はタイマーが止まることがある */
    fun sweep() {
        val late = SystemClock.elapsedRealtime() - until
        if (until == 0L || late < 0) return
        val label = board.primaryClipDescription?.label
        // 裏にいる間は中身が何か分からない。時間どおりなら消し、遅れたなら戻ったときに確かめて消す
        if (label == null && late > LATE_MS) return
        until = 0
        if (label == null || label == LABEL) board.clearPrimaryClip()
    }

    companion object {
        private const val LABEL = "yybrowser-secret"
        private const val CLEAR_AFTER_MS = 60_000L
        private const val LATE_MS = 5_000L
    }
}
