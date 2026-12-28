package dev.yybrowser.images

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yybrowser.data.ShotRule
import dev.yybrowser.data.ShotWatch
import dev.yybrowser.data.Sites
import dev.yybrowser.web.Ads
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Camera
import dev.yybrowser.web.Tab
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ページのスクリーンショット。1 枚ずつと、ドメインを決めて続けて撮るもの。保存は [Downloads] の列で行う。 */
class Shots(private val browser: Browser, private val downloads: Downloads) {
    /** 自動で撮っているところ */
    class Run(val domain: String, val rule: ShotRule) {
        var taken by mutableIntStateOf(0)
            internal set
        var left by mutableLongStateOf(rule.seconds.toLong())
            internal set
        /** 別のドメインやほかの画面にいて、戻るのを待っている */
        var away by mutableStateOf(false)
            internal set
        internal val jobs = mutableListOf<Downloads.Job>()
    }

    var run by mutableStateOf<Run?>(null)
        private set
    private var loop: Job? = null

    /** 今のページを撮る */
    fun one(tab: Tab) {
        browser.scope.launch {
            try {
                downloads.add(shoot(tab, visible(tab) ?: throw IOException("ページが表示されていません")))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                browser.notice("撮れません: ${reason(e)}")
            }
        }
    }

    fun start(domain: String, rule: ShotRule) {
        stop()
        val r = Run(domain, rule)
        run = r
        loop = browser.scope.launch {
            val why = try {
                watch(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "撮れません: ${reason(e)}"
            }
            run = null
            browser.notice("自動スクリーンショットを終えました（${r.taken} 枚）: $why")
        }
    }

    fun stop() {
        loop?.cancel()
        loop = null
        run?.let { browser.notice("自動スクリーンショットを止めました（${it.taken} 枚）") }
        run = null
    }

    /** 終えるまで撮り続け、終えた理由を返す */
    private suspend fun watch(r: Run): String {
        val watch = ShotWatch(r.rule, SystemClock.elapsedRealtime())
        while (true) {
            if (r.jobs.any { it.state == Downloads.State.FAILED || it.state == Downloads.State.STOPPED }) return "保存できないものがあります"
            r.jobs.removeAll { it.state == Downloads.State.DONE }
            val tab = browser.current?.takeIf { within(it, r.domain) }
            val view = tab?.let(::visible)
            val cells = view?.let { Camera.cells(it) }
            val loading = (tab?.progress ?: 100) < 100
            val next = withContext(Dispatchers.Default) { watch.step(SystemClock.elapsedRealtime(), cells, loading) }
            r.away = watch.away
            r.left = watch.left(SystemClock.elapsedRealtime())
            when (next) {
                ShotWatch.Next.WAIT -> {}
                ShotWatch.Next.IDLE -> return "${r.rule.seconds} 秒の間、ページが変わりませんでした"
                ShotWatch.Next.GONE -> return "${r.rule.seconds} 秒の間、${r.domain} に戻りませんでした"
                ShotWatch.Next.TAKE -> {
                    // 粗く見ている間に、別のページへ移っていることがある
                    if (view != null && visible(tab) === view && within(tab, r.domain)) {
                        r.jobs += downloads.add(shoot(tab, view), quiet = true)
                        if (++r.taken >= r.rule.limit) return "上限の枚数になりました"
                    }
                }
            }
            delay(STEP)
        }
    }

    private fun within(tab: Tab, domain: String) = Sites.within(Ads.hostOf(tab.url), domain)

    /** 写せる状態なら、ページか、その全画面の動画。ほかの画面やロックで隠れていれば null */
    private fun visible(tab: Tab): View? =
        (browser.fullscreen ?: tab.web).takeIf { !browser.covered && tab === browser.current && it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0 }

    private suspend fun shoot(tab: Tab, view: View): Shot {
        val page = tab.url
        val bitmap = Camera.take(view)
        val name = "Screenshot_${LocalDateTime.now().format(NAME)}.png"
        val file = downloads.newFile()
        withContext(Dispatchers.Default) {
            try {
                file.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("画像にできません") }
            } catch (e: Throwable) {
                file.delete()
                throw e
            } finally {
                bitmap.recycle()
            }
        }
        return Shot(name, page, tab, file)
    }

    private fun reason(e: Throwable) = if (e is OutOfMemoryError) "メモリーが足りません" else e.message ?: e.javaClass.simpleName

    private companion object {
        /** 変わったかを見る間隔 */
        const val STEP = 700L
        val NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
    }
}

/** 撮ったもの。保存するまでアプリ専用の一時置き場に置く */
class Shot(val name: String, val page: String, val tab: Tab, val file: File)
