package dev.yybrowser.images

import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yybrowser.data.Sites
import dev.yybrowser.net.Http
import dev.yybrowser.web.Ads
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Space
import dev.yybrowser.web.Tab
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ダウンロードの待ち行列。前のものが終わっていなくても足せ、足した順に 1 件ずつ保存する。
 * 大きなファイルが画像の保存を待たせないよう、画像とファイル（zip も）は別の列で進める。
 * 画像として保存する zip は、中身がすべて画像なら 1 枚ずつ保存する。
 * 状態の変更はすべて UI のスレッドで行う。
 */
class Downloads(private val browser: Browser) {
    enum class State(val label: String) { WAITING("待っています"), ACTIVE("保存しています"), DONE("保存しました"), FAILED("保存できません"), STOPPED("止めました") }

    /** 1 件。[image] なら画像としてギャラリーに、違えば「ダウンロード」にそのまま保存する */
    class Job(
        val name: String, val page: String, val src: String, val type: String?, val image: Boolean, val space: Space,
        /** タブを閉じて Cookie が消えても続けられるよう、足したときの Cookie を控える */
        val cookie: String?, val cookies: CookieManager,
        /** ページの中にしかないデータ（blob: など）を移す先と、移す処理。足したときに始める */
        val data: File?, private val load: (Job.() -> Deferred<Unit>)?,
        /** 自動で足したもの。1 件ずつは知らせず、済んだら一覧にも残さない */
        val quiet: Boolean = false,
    ) {
        val site = Sites.clean(Ads.hostOf(page)).orEmpty()
        var state by mutableStateOf(State.WAITING)
        var note by mutableStateOf("")
        var received by mutableLongStateOf(0)
        var total by mutableLongStateOf(-1)
        @Volatile var stop = false
        /** 取得した画像 */
        var picture: Picture? = null
        /** 取得した zip。保存し終えるか、止めるまで置く */
        var zip: File? = null
        /** zip の中の画像の数と、保存した数 */
        var count by mutableIntStateOf(0)
        var done by mutableIntStateOf(0)
        /** 保存した zip の中の画像。再試行で同じものを増やさない */
        val saved = mutableSetOf<String>()
        /** 画像としては保存できないが、元のファイルのままなら保存できる */
        var asFile by mutableStateOf(false)
        /** 画像の列で進めるか */
        val quick = image && !PictureZip.likely(name, type)
        val waiting get() = state == State.WAITING
        val live get() = state == State.WAITING || state == State.ACTIVE
        private var loading: Deferred<Unit>? = null

        fun start() = apply { loading = load?.invoke(this) }

        /** 移し終えるのを待つ。ページの中のデータでなければ null */
        suspend fun local(): File? { loading?.await(); return data }

        /** 移せていなければ、やり直す */
        fun reload() { if (loading?.isCancelled == true) start() }

        fun drop() { loading?.cancel(); data?.delete() }

        /** 同じものを、ファイルのまま保存する */
        fun asFile() = Job(name, page, src, type, false, space, cookie, cookies, data, load).also { it.loading = loading }
    }

    private class Stopped : Exception()

    private val app = browser.app
    val jobs = mutableStateListOf<Job>()
    /** 画像の列と、ファイルの列が動いているか */
    private val running = mutableMapOf(true to false, false to false)
    private var saved = 0
    /** 取得した zip の置き場所（アプリ専用） */
    private val temp = File(app.cacheDir, "zip")

    val live get() = jobs.count { it.live }
    val active get() = jobs.any { it.state == State.ACTIVE }

    init {
        // 途中でアプリが終わったときの残りを消す
        temp.deleteRecursively()
        browser.onWiped = { space -> jobs.removeAll { it.space == space && it.state == State.DONE } }
    }

    fun add(tab: Tab, src: String, image: Boolean, name: String? = null, type: String? = null) {
        if (jobs.any { it.live && it.src == src && it.image == image && it.space == tab.space }) return browser.notice("すでにダウンロードに入っています")
        val web = src.startsWith("http")
        val job = Job(
            name ?: if (web) android.webkit.URLUtil.guessFileName(src, null, null).removeSuffix(".bin") else "画像",
            tab.pageOf(src), src, type, image, tab.space,
            if (web) tab.cookies.getCookie(src) else null, tab.cookies,
            if (web) null else newFile(),
            if (web) null else { -> browser.scope.async { browser.readLocal(tab, src, data!!) { at, size -> if (stop) throw Stopped(); received = at; total = size } } },
        )
        put(job.start())
        browser.notice(if (live > 1) "ダウンロードに追加しました（残り $live 件）" else "ダウンロードしています: ${job.name}")
    }

    /** 撮ったスクリーンショットを足す。ファイルは、保存が済むか一覧から外すと消える */
    fun add(shot: Shot, quiet: Boolean = false): Job =
        Job(shot.name, shot.page, "", "image/png", true, shot.tab.space, null, shot.tab.cookies, shot.file, null, quiet).also(::put)

    private fun put(job: Job) {
        jobs.add(job)
        kick()
    }

    /** アプリ専用の一時置き場の、新しいファイル。残っても次の起動で消える */
    fun newFile(): File { temp.mkdirs(); return File.createTempFile("page", null, temp) }

    fun stop(job: Job) {
        // 保存を終えていれば間に合わない。結果は進めている側が決める
        job.stop = true
        if (job.waiting) end(job, State.STOPPED) else job.note = "止めています…"
    }

    fun retry(list: List<Job>) {
        for (j in list) if (j.state == State.FAILED || j.state == State.STOPPED) {
            j.stop = false
            j.note = ""
            j.received = 0
            j.asFile = false
            j.reload()
            j.state = State.WAITING
            // 足した順ではなく、列の最後に並べ直す
            jobs.remove(j)
            jobs.add(j)
        }
        kick()
    }

    /** 画像ではなかったものを、元のファイルのまま保存し直す。 */
    fun saveAsFile(job: Job) {
        val at = jobs.indexOf(job)
        if (at < 0 || !job.asFile) return
        jobs[at] = job.asFile()
        kick()
    }

    fun forget(list: List<Job>) {
        list.filterNot { it.live }.forEach { jobs.remove(it); it.drop() }
    }

    // ---- 列を進める ----

    private fun kick() {
        for (images in listOf(true, false)) {
            if (running[images] == true) continue
            running[images] = true
            browser.scope.launch {
                try {
                    while (true) process(jobs.firstOrNull { it.waiting && it.quick == images } ?: break)
                } finally {
                    running[images] = false
                }
                if (live == 0 && saved > 0) {
                    if (saved > 1) browser.notice("$saved 件を保存しました")
                    saved = 0
                }
            }
        }
    }

    private suspend fun process(job: Job) {
        job.state = State.ACTIVE
        job.note = ""
        try {
            val result = if (job.image) image(job) else file(job)
            if (!job.quiet) saved++
            end(job, State.DONE, result)
            if (job.quiet) { jobs.remove(job); return }
            if (saved == 1 && live == 0) browser.notice("$result: ${job.name}")
        } catch (e: Stopped) {
            end(job, State.STOPPED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotPictures) {
            job.asFile = true
            fail(job, reason(e))
        } catch (e: OutOfMemoryError) {
            fail(job, "画像が大きすぎます")
        } catch (e: Exception) {
            if (job.stop) end(job, State.STOPPED) else fail(job, reason(e))
        }
    }

    private fun fail(job: Job, why: String) {
        end(job, State.FAILED, why)
        browser.notice("保存できません: ${job.name}（$why）")
    }

    private fun end(job: Job, state: State, note: String = "") {
        job.picture = null
        job.zip?.delete()
        job.zip = null
        if (state == State.DONE) job.drop()
        job.note = note
        job.state = state
    }

    private fun reason(e: Throwable) = e.message ?: e.javaClass.simpleName

    private suspend fun file(job: Job): String {
        val type = job.type?.substringBefore(';')?.trim()?.ifEmpty { null } ?: "application/octet-stream"
        val local = job.local()
        val dir = app.store.settings.site(job.site)?.value.orEmpty()
        withContext(Dispatchers.IO) {
            saveShared(app, image = false, job.name, type, dir) { out ->
                if (local != null) local.inputStream().use { copy(job, it, out) } else {
                    val c = Http.get(job.src, job.cookies, job.page, firstCookie = job.cookie, space = job.space.key)
                    try {
                        job.total = c.contentLengthLong
                        c.inputStream.use { copy(job, it, out) }
                    } finally {
                        c.disconnect()
                    }
                }
            }
        }
        return "「ダウンロード${if (dir.isEmpty()) "" else "/$dir"}」に保存しました"
    }

    private fun copy(job: Job, input: InputStream, out: OutputStream, limit: Int = 0) {
        val buf = ByteArray(64 * 1024)
        var sum = 0L
        var shown = 0L
        while (true) {
            val n = input.read(buf)
            if (job.stop) throw Stopped()
            if (n < 0) break
            sum += n
            if (limit in 1 until sum) throw IOException("大きすぎます（${limit / 1024 / 1024} MB まで）")
            out.write(buf, 0, n)
            if (sum - shown > 512 * 1024) { shown = sum; job.received = sum }
        }
        // 途中で切れたものを、保存できたことにしない
        if (job.total in (sum + 1)..Long.MAX_VALUE) throw IOException("通信が途中で切れました")
        job.received = sum
    }

    private suspend fun image(job: Job): String {
        fetch(job)
        val zip = job.zip ?: return store(job, job.picture!!)
        return withContext(Dispatchers.IO) { PictureZip(zip).also { z -> try { z.check() } catch (e: Throwable) { z.close(); throw e } } }.use { unpack(job, it) }
    }

    /** zip の中の画像を 1 枚ずつ保存する。読めない画像は飛ばし、最後に知らせる。 */
    private suspend fun unpack(job: Job, zip: PictureZip): String {
        job.count = zip.entries.size
        job.done = zip.entries.count { PictureZip.key(it) in job.saved }
        var result = ""
        var broken = 0
        for (e in zip.entries) {
            val key = PictureZip.key(e)
            if (key in job.saved) continue
            if (job.stop) throw Stopped()
            val p = try {
                withContext(Dispatchers.IO) { zip.read(e) }
            } catch (x: IOException) {
                broken++
                continue
            }
            result = store(job, p)
            job.saved += key
            job.done++
        }
        if (broken > 0) throw IOException("${job.count} 枚のうち $broken 枚は、壊れているか大きすぎます。ほかは保存しました")
        return "${job.count} 枚を$result"
    }

    private suspend fun store(job: Job, p: Picture): String {
        if (job.stop) throw Stopped()
        val dir = app.store.settings.site(job.site)?.value.orEmpty()
        withContext(Dispatchers.IO) { saveShared(app, image = true, p.name, p.mime, dir) { it.write(p.bytes) } }
        return "ギャラリーに保存しました" + if (dir.isEmpty()) "" else "（$dir）"
    }

    /** 取得して、画像なら [Job.picture] に、zip なら [Job.zip] に置く。種類は中身で決める。 */
    private suspend fun fetch(job: Job) {
        val local = job.local()
        withContext(Dispatchers.IO) {
            if (local != null) return@withContext take(job, local.inputStream(), null, null)
            val c = Http.get(job.src, job.cookies, job.page, if (job.quick) IMAGES else "*/*", firstCookie = job.cookie, space = job.space.key)
            try {
                job.total = c.contentLengthLong
                take(job, c.inputStream, c.getHeaderField("Content-Disposition"), c.contentType)
            } finally {
                c.disconnect()
            }
        }
    }

    private fun take(job: Job, stream: InputStream, disposition: String?, type: String?) = stream.buffered().use { input ->
        input.mark(64)
        val zip = PictureZip.matches(input.head())
        input.reset()
        if (zip) {
            temp.mkdirs()
            val file = File.createTempFile("zip", null, temp)
            try {
                file.outputStream().use { copy(job, input, it) }
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
            job.zip = file
        } else {
            val out = ByteArrayOutputStream()
            copy(job, input, out, Picture.MAX_BYTES)
            val bytes = out.toByteArray()
            // スクリーンショットは URL がなく、名前を決めてある
            job.picture = if (job.src.isEmpty()) Picture.named(job.name, bytes) else Picture.of(bytes, job.src, disposition, type)
        }
    }

    private companion object {
        const val IMAGES = "image/webp,image/png,image/jpeg,image/gif,image/*;q=0.8,*/*;q=0.5"
    }
}
