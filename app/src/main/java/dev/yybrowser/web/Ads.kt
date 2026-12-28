package dev.yybrowser.web

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yybrowser.core.Native
import dev.yybrowser.data.Store
import dev.yybrowser.net.Http
import dev.yybrowser.net.readAtMost
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 広告ブロック。照合は yyeditor の yy-adblock（Rust）、リストのダウンロードはここで行う。 */
class Ads(private val dir: File, private val store: Store) {
    /** 使っている規則の数 */
    var rules by mutableStateOf(0)
        private set
    var updating by mutableStateOf(false)
        private set

    private val ready = CountDownLatch(1)
    private val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)

    /** まずキャッシュからエンジンを作り、期限の切れたリストを取り直す。 */
    fun start() = update(force = false)

    @Synchronized
    fun update(force: Boolean) {
        if (updating) return
        updating = true
        thread(name = "adblock") {
            try {
                rebuild()
                if (rules > 0) ready.countDown()
                val due = store.settings.lists.filter { it.enabled && (force || Native.adsDue(dir.path, it.url)) }
                val got = due.map { l -> l to java.util.concurrent.CompletableFuture.supplyAsync { download(l.url) } }
                if (got.count { it.second.join() } > 0) rebuild()
            } catch (e: Exception) {
                Log.e("yybrowser", "広告ブロックを更新できません", e)
            } finally {
                ready.countDown()
                updating = false
            }
        }
    }

    private fun rebuild() {
        rules = Native.adsBuild(dir.path, store.settings.lists.filter { it.enabled }.joinToString("\n") { it.url })
    }

    private fun download(url: String): Boolean = try {
        val body = Http.get(url).inputStream.use { it.readAtMost(30 * 1024 * 1024) }
        Native.adsStore(dir.path, url, body)
    } catch (e: IOException) {
        Native.adsFail(dir.path, url, e.message ?: e.javaClass.simpleName)
        false
    } catch (e: dev.yybrowser.core.NativeException) {
        false // 理由は Rust 側が記録している
    }

    fun state(url: String): String = Native.adsState(dir.path, url)

    /** このページで広告を止めるか。 */
    fun activeOn(page: String): Boolean = store.settings.let { it.adblock && !allowed(hostOf(page), it.adAllow) }

    /** 要求を止めるか（WebView の別のスレッドから呼ばれる）。 */
    fun blocks(url: String, page: String, kinds: String): Boolean {
        if (!activeOn(page)) return false
        // 起動した直後は、エンジンができるまで少しだけ待つ
        if (ready.count > 0) ready.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        return Native.shouldBlock(url, page, kinds)
    }

    companion object {
        fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull()
            ?: url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringAfterLast('@').substringBefore(':')

        fun allowed(host: String, allow: Set<String>) = allow.any { host == it || host.endsWith(".$it") }

        /** WebView は要求の種類を教えないので、ヘッダーと拡張子から推し量る。 */
        fun kinds(url: String, headers: Map<String, String>): String {
            fun header(n: String) = headers.entries.firstOrNull { it.key.equals(n, true) }?.value.orEmpty()
            val accept = header("Accept")
            val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
            return when {
                accept.startsWith("text/html") -> "sub_frame"
                accept.startsWith("text/css") -> "stylesheet"
                accept.startsWith("image/") -> "image"
                header("Range").isNotEmpty() || ext in MEDIA -> "media"
                ext in FONTS -> "font"
                ext == "css" -> "stylesheet"
                ext in IMAGES -> "image"
                ext == "js" || ext == "mjs" -> "script"
                header("Origin").isNotEmpty() || header("X-Requested-With").equals("XMLHttpRequest", true) -> "xmlhttprequest"
                else -> "script|xmlhttprequest"
            }
        }

        private val MEDIA = setOf("mp4", "webm", "m4a", "m4v", "mp3", "ogg", "ts", "m3u8", "mpd")
        private val FONTS = setOf("woff", "woff2", "ttf", "otf")
        private val IMAGES = setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico")
    }
}
