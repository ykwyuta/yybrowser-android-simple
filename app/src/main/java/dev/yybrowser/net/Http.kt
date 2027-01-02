package dev.yybrowser.net

import android.webkit.CookieManager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

object Http {
    /** 接続を開く。ブラウザのプロキシと DNS を通すものに、起動時に入れ替わる（[dev.yybrowser.web.Gateway]） */
    @Volatile
    var open: (URL, space: String, page: String?) -> HttpURLConnection = { u, _, _ -> u.openConnection() as HttpURLConnection }

    /** WebView と同じ UA を名乗る（起動時に入る） */
    @Volatile
    var userAgent = "yybrowser"

    /**
     * GET する。転送は自分でたどり、Cookie は転送先ごとに引き直す（別のサイトに渡さないため）。
     * [space] は、どのタブのグループとして通信するか（空ならブラウザ全体の設定に従う）。
     * [firstCookie] は、[cookies] から消えていたときに最初の要求だけに付ける。成功（2xx）でなければ例外。
     */
    fun get(url: String, cookies: CookieManager? = null, referer: String? = null, accept: String = "*/*", agent: String = userAgent, firstCookie: String? = null, space: String = ""): HttpURLConnection {
        var u = URL(url)
        repeat(10) { hop ->
            if (u.protocol != "http" && u.protocol != "https") throw IOException("開けない URL です")
            val c = open(u, space, referer)
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept", accept)
            (cookies?.getCookie(u.toString()) ?: firstCookie?.takeIf { hop == 0 })?.let { c.setRequestProperty("Cookie", it) }
            refererFor(referer, u)?.let { c.setRequestProperty("Referer", it) }
            val code = c.responseCode
            if (code in 200..299) return c
            val next = c.getHeaderField("Location")
            c.disconnect()
            if (code !in 300..399 || next == null) throw IOException("HTTP $code")
            u = URL(u, next)
        }
        throw IOException("転送が多すぎます")
    }

    /** ブラウザの既定（strict-origin-when-cross-origin）と同じ Referer。 */
    internal fun refererFor(page: String?, target: URL): String? {
        val p = runCatching { URL(page) }.getOrNull() ?: return null
        if (p.protocol != "http" && p.protocol != "https") return null
        if (p.protocol == "https" && target.protocol != "https") return null
        val same = p.protocol == target.protocol && p.authority == target.authority
        return if (same) page!!.substringBefore('#') else "${p.protocol}://${p.authority}/"
    }
}

fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > limit) throw IOException("大きすぎます（${limit / 1024 / 1024} MB まで）")
        out.write(buf, 0, n)
    }
}
