package dev.yybrowser.net

import dev.yybrowser.data.Names
import dev.yybrowser.data.Network
import dev.yybrowser.data.ReverseRoute
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * 転送先のページに書かれた URL を、ページを開いた名前とパスに直す。
 *
 * 文字の種類を問わず元のバイトを保てるよう、中身は ISO-8859-1 の文字列として扱う（探すのは ASCII だけ）。
 * スクリプトが動かしながら組み立てる URL は、ページの側の `routes.js` が直す。
 */
internal class Rewriter(private val net: Network, private val from: Names.Authority, private val route: ReverseRoute) {
    enum class Kind { HTML, CSS, SCRIPT, DATA }

    /** 転送先の出所 → 転送。今の転送を先にする */
    private val origins: Map<String, List<ReverseRoute>> =
        (listOf(route) + net.routes.filter { it.enabled && it.id != route.id && !it.host.startsWith("*.") })
            .mapNotNull { r -> Names.authority(r.target)?.let { it.origin to r } }.groupBy({ it.first }, { it.second })

    fun rewrite(text: String, kind: Kind): String {
        val t = absolute(text)
        return when (kind) {
            Kind.HTML -> modules(css(tags(t)))
            Kind.CSS -> css(t)
            Kind.SCRIPT -> modules(t)
            Kind.DATA -> t
        }
    }

    /** `http://転送先/…`。スクリプトや JSON の中の `http:\/\/` と、ws: も */
    fun absolute(text: String) = ABSOLUTE.replace(text) { m ->
        val (scheme, slashes, authority, rest) = m.destructured
        val secure = scheme.lowercase().let { if (it.isEmpty()) from.https else it == "https" || it == "wss" }
        // 「//」で始まるものは、ページと同じ方式なので、どちらでも当たるとみなす
        val to = (if (scheme.isEmpty()) listOf(false, true) else listOf(secure)).firstNotNullOfOrNull { s ->
            Names.authority((if (s) "https://" else "http://") + authority)?.let { origins[it.origin] }
        } ?: return@replace m.value
        val escaped = '\\' in slashes
        val path = if (escaped) rest.replace("\\/", "/") else rest
        val r = to.firstOrNull { path.isEmpty() || it.inward(path.ifEmpty { "/" }) != path || it.covers(path) } ?: return@replace m.value
        val out = if (path.isEmpty() && r.path == "/") "" else r.inward(path.ifEmpty { "/" })
        val head = when (scheme.lowercase()) { "" -> ""; "ws", "wss" -> if (from.https) "wss:" else "ws:"; else -> if (from.https) "https:" else "http:" }
        head + slashes + (if (r.id == route.id) from.host else r.host) + if (escaped) out.replace("/", "\\/") else out
    }

    /** `/` で始まるパス */
    private fun rooted(path: String): String {
        // 同じ名前の、ほかの転送に向けたものはそのままにする
        val other = net.route(from.host, path)
        return if (other != null && other.id != route.id && other.path != "/") path else route.inward(path)
    }

    private fun tags(text: String) = TAG.replace(text) { m ->
        var t = ATTRIBUTE.replace(m.value) { a -> a.groupValues[1] + a.groupValues[2] + rooted(a.groupValues[3]) }
        t = SRCSET.replace(t) { s -> s.groupValues[1] + SRC.replace(s.groupValues[2]) { it.groupValues[1] + rooted(it.groupValues[2]) } }
        t = REFRESH.replace(t) { it.groupValues[1] + rooted(it.groupValues[2]) }
        // 中身を直すと合わなくなる。別のサイトのものの検査は残す
        if (INTEGRITY.containsMatchIn(t) && !ELSEWHERE.containsMatchIn(t.replace(from.origin, ""))) INTEGRITY.replace(t, "") else t
    }

    private fun css(text: String) = CSS.replace(text) { it.groupValues[1] + rooted(it.groupValues[2]) }
    private fun modules(text: String) = MODULE.replace(text) { it.groupValues[1] + rooted(it.groupValues[2]) }

    companion object {
        private const val PATH = """/(?!/)[^"'\s<>)\\]*"""
        private val ABSOLUTE = Regex("""(?:\b(https?|wss?):|(?<=["'(=\s]))(\\?/\\?/)([A-Za-z0-9][A-Za-z0-9.-]*(?::\d+)?|\[[0-9A-Fa-f:.]+](?::\d+)?)(?![\w.@-])((?:\\?/[A-Za-z0-9._~%!$&*+,;=:@-]*)*)""", RegexOption.IGNORE_CASE)
        private val TAG = Regex("""<[a-zA-Z][^<>]*>""")
        private val ATTRIBUTE = Regex("""(\s(?:href|src|action|formaction|poster|data|data-src|data-href|background|manifest)\s*=\s*)(["']?)($PATH)""", RegexOption.IGNORE_CASE)
        private val SRCSET = Regex("""(\s(?:srcset|imagesrcset|data-srcset)\s*=\s*["'])([^"']*)""", RegexOption.IGNORE_CASE)
        private val SRC = Regex("""(^\s*|,\s*)(/(?!/)[^\s,]*)""")
        private val REFRESH = Regex("""(\scontent\s*=\s*["']?\s*\d+\s*;\s*url=\s*)($PATH)""", RegexOption.IGNORE_CASE)
        private val INTEGRITY = Regex("""\sintegrity\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE)
        private val ELSEWHERE = Regex("""\s(?:src|href)\s*=\s*["']?\s*(?:https?:)?//""", RegexOption.IGNORE_CASE)
        private val CSS = Regex("""(url\(\s*["']?|@import\s+["'])($PATH)""", RegexOption.IGNORE_CASE)
        private val MODULE = Regex("""((?:\bfrom|\bimport|\bimportScripts\s*\(|\bimport\s*\()\s*["'])($PATH)""")

        fun kind(type: String?): Kind? = when (val t = type.orEmpty().substringBefore(';').trim().lowercase()) {
            "text/html", "application/xhtml+xml", "image/svg+xml" -> Kind.HTML
            "text/css" -> Kind.CSS
            "text/javascript", "application/javascript", "application/x-javascript" -> Kind.SCRIPT
            "application/json", "application/manifest+json", "application/xml", "text/xml" -> Kind.DATA
            else -> if (t.endsWith("+json") || t.endsWith("+xml")) Kind.DATA else null
        }
    }
}

/** HTTP の区切りを外した中身 */
internal class Framed(private val from: InputStream, private val size: Long) : InputStream() {
    private var left = if (size == CHUNKED) 0 else if (size == TO_END) Long.MAX_VALUE else size
    private var begun = false
    private var done = false

    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (left == 0L && size == CHUNKED && !done) {
            if (begun) Head.line(from)
            begun = true
            val line = Head.line(from) ?: throw EOFException()
            left = line.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw IOException("区切りが正しくありません")
            if (left == 0L) { done = true; while ((Head.line(from) ?: throw EOFException()).isNotEmpty()) Unit }
        }
        if (left == 0L) return -1
        val n = from.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) { if (size == TO_END) { left = 0; return -1 }; throw EOFException() }
        left -= n
        return n
    }
}
