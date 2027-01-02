package dev.yybrowser.net

import android.annotation.SuppressLint
import dev.yybrowser.data.HeaderLines
import dev.yybrowser.data.Names
import dev.yybrowser.data.Network
import dev.yybrowser.data.ProxyKind
import dev.yybrowser.data.ReverseRoute
import dev.yybrowser.data.Upstream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * WebView の通信を受ける、端末の中だけの中継。WebView のプロキシはアプリ全体に 1 つしか決められないので、
 * いったんここで受け、グループ（認証の名前で見分ける）と通信先から、使うプロキシ・DNS・転送先を決める。
 *
 * 127.0.0.1 はほかのアプリからも届くので、起動ごとに変わる合言葉のない接続は断る。
 */
class Relay(
    private val network: () -> Network,
    /** 暗号化して置いてあるもの。プロキシか転送の id ならパスワード、`id` + [HEADERS] なら送るヘッダー */
    private val secret: (String) -> String,
    /** リバースプロキシの証明書を作る証明局（なければ作る） */
    private val authority: () -> Authority,
    /** もう作ってある証明局 */
    private val known: () -> Authority?,
    private val report: (String) -> Unit,
    /** 通信先に名乗るクライアント証明書 */
    private val client: (host: String) -> Client? = { null },
) {
    val token = random()
    val realm = "yybrowser-" + random()
    private val server = ServerSocket(0, 256, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val port: Int get() = server.localPort
    private val pool = Executors.newCachedThreadPool { Thread(null, it, "relay", 256 * 1024).apply { isDaemon = true } }
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val leaves = ConcurrentHashMap<String, SSLContext>()

    private val trust = context(Trust(known))
    private val blind by lazy { context(Blind()) }

    /** [host] につなぐための TLS。公に信じられている証明局と自分の証明局を信じ、求められればクライアント証明書を送る */
    fun tlsFor(host: String): SSLContext = tlsFor(host, true)
    private fun tlsFor(host: String, check: Boolean): SSLContext =
        client(host)?.let { context(if (check) Trust(known) else Blind(), Identity(it)) } ?: if (check) trust else blind

    init {
        pool.execute {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: IOException) { if (server.isClosed) break; Thread.sleep(100); continue }
                pool.execute { using(s) { runCatching { serve(s) } } }
            }
        }
    }

    // ---- どのページのための通信か ----

    /** [page] は表示しているページのドメイン。[sure] でなければ推し量ったもの */
    private class Who(val space: String, val page: String?, val sure: Boolean)
    private class Tunnel(val choice: String, val client: Socket)

    /** 通信先（グループと名前）を、最後に求めたページ */
    private val pages = ConcurrentHashMap<Pair<String, String>, String>()
    /** グループごとの、最後に見せたページ。どのページのものか分からない通信（WebSocket や転送の先）に使う */
    private val shown = ConcurrentHashMap<String, String>()
    private val tunnels = ConcurrentHashMap<Pair<String, String>, MutableSet<Tunnel>>()

    fun show(space: String, page: String) { shown[space] = page }

    /**
     * [page] が、これから [host] に求める。WebView はつながったままの接続をほかのページとも使い回すので、
     * 別のプロキシを通っているものは、ここで切ってつなぎ直させる。
     */
    fun expect(space: String, page: String, host: String) {
        val key = space to host
        pages[key] = page
        val choice = network().choose(space, host, page)
        tunnels[key]?.filter { it.choice != choice }?.forEach { runCatching { it.client.close() } }
    }

    private fun who(name: String, host: String): Who {
        // アプリ自身の通信は、ページも名乗る
        if ('|' in name) return Who(name.substringBefore('|'), name.substringAfter('|').ifEmpty { null }, true)
        return pages[name to host]?.let { Who(name, it, true) } ?: Who(name, shown[name], false)
    }

    /** 設定を変えたとき、前の道を通っている接続を残さない */
    fun drop() {
        leaves.clear()
        pages.clear()
        open.toList().forEach { runCatching { it.close() } }
    }

    fun close() {
        server.close()
        drop()
        pool.shutdownNow()
    }

    /** [u] を通して [host]:443 までつながるか。だめなら例外 */
    fun test(u: Upstream, password: String, host: String) = using(via(u, password, host, 443)) { tls(it, host, 443, true) }

    private inline fun <T> using(s: Socket, block: (Socket) -> T): T {
        open += s
        try { return block(s) } finally { open -= s; runCatching { s.close() } }
    }

    // ---- 受ける ----

    private fun serve(client: Socket) {
        client.tcpNoDelay = true
        // 接続を使い回すのを待つ間の長さ
        client.soTimeout = 120_000
        val input = BufferedInputStream(client.getInputStream(), BUFFER)
        val out = client.getOutputStream()
        val held = Held()
        held.use { while (true) {
            val head = Head.read(input) ?: return
            val name = login(head)
            if (name == null) {
                // HttpURLConnection は、同じ接続で CONNECT をやり直す
                val more = head.body(response = false) == 0L
                out.write(
                    "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"$realm\"\r\nContent-Length: 0\r\nConnection: ${if (more) "keep-alive" else "close"}\r\n\r\n".toByteArray(),
                )
                if (more) continue else return
            }
            if (head.method == "CONNECT") return tunnel(name, head, client, input, out)
            val to = Names.authority(head.target)?.takeUnless { it.https } ?: return answer(out, 400, "この形の要求は受けられません")
            val path = head.target.substringAfter("://").let { t -> t.indexOfAny(charArrayOf('/', '?')).let { if (it < 0) "/" else t.substring(it) } }.let { if (it.startsWith('/')) it else "/$it" }
            if (!exchange(who(name, to.host), to, path, head, client, input, out, held)) return
        } }
    }

    /** 中継に名乗った名前（グループか、アプリ自身なら「グループ|ページ」） */
    private fun login(head: Head): String? {
        val sent = head["Proxy-Authorization"]?.takeIf { it.startsWith("Basic ", true) }?.drop(6) ?: return null
        val (name, pass) = runCatching { Base64.getDecoder().decode(sent.trim()).decodeToString().split(':', limit = 2) }.getOrNull()?.takeIf { it.size == 2 } ?: return null
        return name.takeIf { MessageDigest.isEqual(pass.toByteArray(), token.toByteArray()) }
    }

    private fun tunnel(name: String, head: Head, client: Socket, input: InputStream, out: OutputStream) {
        val at = Names.authority("http://${head.target}") ?: return answer(out, 400, "この形の要求は受けられません")
        val ok = "HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray()
        if (network().hosts(at.host) && (at.port == 443 || at.port == 80)) {
            val https = at.port == 443
            val secure = if (https) leaf(at.host) else null
            out.write(ok)
            var inner: Socket = client
            var source = input
            if (secure != null) {
                inner = (secure.socketFactory.createSocket(client, at.host, at.port, true) as SSLSocket).apply { useClientMode = false; startHandshake() }
                source = BufferedInputStream(inner.inputStream, BUFFER)
            }
            val sink = inner.getOutputStream()
            val me = Names.Authority(https, at.host, at.port, "")
            val held = Held()
            held.use { while (true) {
                val h = Head.read(source) ?: return
                if (!exchange(Who(name.substringBefore('|'), null, true), me, h.target, h, inner, source, sink, held)) return
            } }
        }
        val who = who(name, at.host)
        val mine = Tunnel(network().choose(who.space, at.host, who.page, who.sure), client)
        // つなぐ間に別のページが求めても切れるように、先に書いておく
        val all = tunnels.computeIfAbsent(name to at.host) { ConcurrentHashMap.newKeySet() }
        all += mine
        try {
            val up = try { dial(who, at.host, at.port) } catch (e: IOException) { return fail(out, at.host, e) }
            using(up) {
                out.write(ok)
                pipe(client, input, out, up)
            }
        } finally {
            all -= mine
        }
    }

    // ---- HTTP のやり取り ----

    /** 転送先との接続 */
    private inner class Link(val key: String, val socket: Socket) : AutoCloseable {
        val reply = BufferedInputStream(socket.getInputStream(), BUFFER)
        init { open += socket }
        override fun close() { open -= socket; runCatching { socket.close() } }
    }

    /** 次の要求のために取っておく、転送先との接続 */
    private class Held : AutoCloseable {
        private var link: Link? = null
        fun put(l: Link) { link = l }
        fun take(key: String): Link? = link.also { link = null }?.let { if (it.key == key) it else { it.close(); null } }
        override fun close() { link?.close() }
    }

    /** 1 往復を渡す。同じ接続で続けられれば true */
    private fun exchange(who: Who, from: Names.Authority, path: String, head: Head, client: Socket, input: InputStream, out: OutputStream, held: Held): Boolean {
        val net = network()
        val mine = net.hosts(from.host) && from.port == if (from.https) 443 else 80
        val route = if (mine) net.route(from.host, path) else null
        if (mine && route == null) {
            // ページの中の「/…」が直されずに出てきたもの。求めたページの転送に送り直す
            val page = head["Referer"]?.takeIf { it.startsWith(from.origin + "/") }?.removePrefix(from.origin)?.let { net.route(from.host, it) }
            val right = page?.takeIf { it.rewrite }?.inward(path)
            if (right == null || right == path || !page.matches(right)) { answer(out, 404, "${from.host} の、このパスの転送先がありません"); return false }
            copy(head.body(response = false), input, Nowhere)
            out.write("HTTP/1.1 307 Temporary Redirect\r\nLocation: $right\r\nCache-Control: no-store\r\nContent-Length: 0\r\n\r\n".toByteArray())
            return true
        }
        val to = route?.let { Names.authority(it.target) } ?: from
        val u = try { upstream(net, who, to.host) } catch (e: IOException) { fail(out, to.host, e); return false }
        // HTTP のプロキシには、つなぎ先を書いたまま渡す
        val whole = u?.takeIf { route == null && it.kind != ProxyKind.SOCKS5 }?.let { it to secret(it.id) }
        val upgrade = head["Upgrade"]?.takeIf { head.lists("Connection", "upgrade") }
        val last = head.lists("Connection", "close") || head.lists("Proxy-Connection", "close")
        val body = head.body(response = false)
        request(head, from, to, path, route, whole, upgrade)

        // 相手が閉じかけている接続に当たったら送り直すので、二度送ってよいものだけに使う
        var link = held.take("${to.origin} ${route?.id} ${u?.id}").let { if (it == null || (body == 0L && upgrade == null && (head.method == "GET" || head.method == "HEAD"))) it else { it.close(); null } }
        var sent: Boolean
        var answer: Head
        while (true) {
            val old = link != null
            val l = link ?: try {
                Link("${to.origin} ${route?.id} ${u?.id}", if (whole != null) enter(whole.first) else dial(who, to.host, to.port).let { raw ->
                    if (!to.https) raw else closing(raw) { tls(raw, to.host, to.port, route?.insecure != true) }
                })
            } catch (e: IOException) {
                fail(out, to.host, e)
                return false
            }
            link = l
            // 答えの途中で長く黙るもの（待ち受けの通信など）も切らない
            l.socket.soTimeout = 600_000
            sent = true
            try {
                try {
                    l.socket.getOutputStream().run { write(head.bytes()); copy(body, input, this) }
                } catch (e: IOException) {
                    // 受け取りを途中でやめ、答えだけを返すサーバーがある
                    sent = false
                }
                do answer = Head.read(l.reply) ?: throw EOFException("応答がありません") while (answer.status in 100..199 && answer.status != 101)
                // そのまま渡すと、WebView は中継への認証と取り違える
                if (answer.status == 407) throw Refused(if (whole != null) BAD_LOGIN else "サーバーの応答が正しくありません（HTTP 407）")
                break
            } catch (e: IOException) {
                l.close()
                link = null
                if (old && e !is Refused) continue
                fail(out, to.host, e)
                return false
            }
        }
        val up = link!!
        var again = false
        try {
            if (route != null) rewrite(net, answer, from, to, route)
            if (answer.status == 101) {
                if (upgrade == null) return false
                answer.drop("Connection", "Keep-Alive")
                answer.headers += "Connection" to "Upgrade"
                out.write(answer.bytes())
                client.soTimeout = 0
                up.socket.soTimeout = 0
                pipe(client, input, out, up.socket, up.reply)
                return false
            }
            val none = head.method == "HEAD" || answer.status == 204 || answer.status == 304
            val size = if (none) 0 else answer.body(response = true)
            val reusable = sent && size != TO_END && answer.line.startsWith("HTTP/1.1") && !answer.lists("Connection", "close") && !answer.lists("Proxy-Connection", "close")
            val zip = answer["Content-Encoding"]?.trim()?.lowercase().orEmpty().ifEmpty { "identity" }
            val kind = if (route?.rewrite == true && answer.status != 206 && zip in READABLE) Rewriter.kind(answer["Content-Type"]) else null
            answer.hopByHop()
            answer.line = "HTTP/1.1 " + answer.line.substringAfter(' ')
            val keep = sent && !last && (size != TO_END || kind != null)
            answer.headers += "Connection" to if (keep) "keep-alive" else "close"
            if (kind != null && none) answer.drop("Content-Length")
            if (kind != null && size != 0L) {
                text(answer, Framed(up.reply, size), zip != "identity", out) { Rewriter(net, from, route!!).rewrite(it, kind) }
            } else {
                if (size == CHUNKED) answer.drop("Content-Length")
                out.write(answer.bytes())
                copy(size, up.reply, out)
            }
            again = reusable && keep
            return keep
        } finally {
            if (again) held.put(up) else up.close()
        }
    }

    /** 中身を直して渡す。大きすぎるものは、直さずに流す */
    private fun text(answer: Head, body: InputStream, zipped: Boolean, out: OutputStream, change: (String) -> String) {
        val plain = if (zipped) GZIPInputStream(body, BUFFER) else body
        val b = ByteArray(BUFFER)
        val all = ByteArrayOutputStream()
        var n = 0
        while (all.size() <= REWRITE_LIMIT) { n = plain.read(b); if (n < 0) break; all.write(b, 0, n) }
        answer.drop("Content-Encoding", "Content-Length", "Transfer-Encoding")
        if (n < 0) {
            val bytes = change(all.toString("ISO-8859-1")).toByteArray(Charsets.ISO_8859_1)
            answer.headers += "Content-Length" to bytes.size.toString()
            out.write(answer.bytes() + bytes)
        } else {
            answer.headers += "Transfer-Encoding" to "chunked"
            out.write(answer.bytes())
            fun chunk(x: ByteArray, size: Int) { out.write("${size.toString(16)}\r\n".toByteArray()); out.write(x, 0, size); out.write("\r\n".toByteArray()) }
            chunk(all.toByteArray(), all.size())
            while (true) { n = plain.read(b); if (n < 0) break; if (n > 0) chunk(b, n) }
            out.write("0\r\n\r\n".toByteArray())
        }
        // 次の答えと混ざらないよう、残りを読み切る
        while (body.read(b) >= 0) Unit
        out.flush()
    }

    /**
     * 利用者が決めたヘッダーとパスワードを付ける。よそのサイトのページが、利用者の名前で転送先を操作できないよう、
     * 別のサイトからの要求には付けない（リンクで開いたときは付ける）。
     */
    private fun sign(head: Head, from: Names.Authority, route: ReverseRoute) {
        val site = head["Sec-Fetch-Site"]
        val foreign = if (site != null) site.equals("cross-site", true) else head["Origin"]?.let { it != from.origin } == true
        val link = head.method == "GET" && head["Sec-Fetch-Mode"].equals("navigate", true) && head["Sec-Fetch-Dest"].equals("document", true)
        if (foreign && !link) return
        // ページが自分で付けたものは変えない
        if (route.user.isNotEmpty() && head["Authorization"] == null) head["Authorization"] = basic(route.user, secret(route.id))
        put(head, secret(route.id + HEADERS))
    }

    private fun put(head: Head, lines: String) {
        for ((n, v) in HeaderLines.parse(lines).orEmpty()) if (v.isEmpty()) head.drop(n) else head[n] = v
    }

    private fun request(head: Head, from: Names.Authority, to: Names.Authority, path: String, route: ReverseRoute?, whole: Pair<Upstream, String>?, upgrade: String?) {
        head.hopByHop()
        if (upgrade != null) head.headers += listOf("Connection" to "Upgrade", "Upgrade" to upgrade)
        if (route != null) {
            sign(head, from, route)
            // 直せる形で受け取る
            if (route.rewrite) head["Accept-Encoding"] = "gzip"
            head.drop("X-Forwarded-Host", "X-Forwarded-Proto", "Forwarded", "X-Forwarded-For")
            head.headers += listOf("X-Forwarded-Host" to from.name, "X-Forwarded-Proto" to if (from.https) "https" else "http")
            if (!route.keepHost) {
                head["Host"] = to.name
                // Host と食い違うと、別のサイトからの要求として断るサーバーがある
                if (head["Origin"] == from.origin) head["Origin"] = to.origin
                head["Referer"]?.takeIf { it.startsWith(from.origin + "/") }?.let { head["Referer"] = to.origin + route.outward(it.removePrefix(from.origin)) }
            }
        }
        if (whole != null) credentials(whole.first, whole.second)?.let { head.headers += "Proxy-Authorization" to it }
        head.line = "${head.method} ${if (whole != null) from.origin + path else route?.outward(path) ?: path} HTTP/1.1"
    }

    /** 転送先の名前やパスが入った答えを、ページから見た形に直す */
    private fun rewrite(net: Network, answer: Head, from: Names.Authority, to: Names.Authority, route: ReverseRoute) {
        answer["Location"]?.let { l ->
            val inside = l.removePrefix(to.origin).takeIf { l.startsWith(to.origin) && (it.isEmpty() || it[0] in "/?") }
            when {
                inside != null -> answer["Location"] = from.origin + route.inward(inside.ifEmpty { "/" })
                l.startsWith('/') && !l.startsWith("//") -> answer["Location"] = route.inward(l)
            }
        }
        val urls = Rewriter(net, from, route)
        answer.headers.replaceAll { (n, v) ->
            if (route.rewrite && TEXTS.any { it.equals(n, true) }) n to urls.absolute(v)
            else if (!n.equals("Set-Cookie", true)) n to v else n to v.split(';').mapNotNull { part ->
                val (k, x) = part.trim().split('=', limit = 2).let { it[0].lowercase() to it.getOrElse(1) { "" }.trim() }
                when {
                    k == "domain" && !dev.yybrowser.data.Sites.within(from.host, x.removePrefix(".").lowercase()) -> null
                    k == "path" -> "Path=" + route.inward(x)
                    else -> part.trim()
                }
            }.joinToString("; ")
        }
        put(answer, route.reply)
    }

    private fun fail(out: OutputStream, host: String, e: IOException) {
        val why = when (e) {
            is Refused -> e.message!!
            is UnknownHostException -> "名前が見つかりません"
            is SocketTimeoutException -> "時間切れです"
            is SSLException -> "証明書を確かめられないか、暗号化した接続ができません"
            else -> e.message ?: e.javaClass.simpleName
        }
        val text = "$host につながりません: $why"
        report(text)
        answer(out, 502, text)
    }

    private fun answer(out: OutputStream, status: Int, text: String) {
        val safe = text.replace("&", "&amp;").replace("<", "&lt;")
        val body = "<!doctype html><meta charset=utf-8><meta name=viewport content=width=device-width><title>$status</title><p>$safe</p><p><small>yybrowser</small></p>".toByteArray()
        out.write("HTTP/1.1 $status yybrowser\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
    }

    // ---- つなぐ ----

    private fun upstream(net: Network, who: Who, host: String): Upstream? {
        val id = net.choose(who.space, host, who.page, who.sure)
        if (id == Network.DIRECT) return null
        // 直接つなぐと、隠すつもりの相手に見えてしまう
        return net.proxies.firstOrNull { it.id == id } ?: throw Refused("指定したプロキシの設定がありません")
    }

    private fun dial(who: Who, host: String, port: Int): Socket {
        val net = network()
        val u = upstream(net, who, host) ?: return direct(host, port)
        return via(u, secret(u.id), net.address(host) ?: host, port)
    }

    private fun direct(host: String, port: Int): Socket {
        val all = network().address(host)?.let { arrayOf(Names.ip(it)!!) } ?: Names.ip(host)?.let { arrayOf(it) } ?: InetAddress.getAllByName(host)
        var last: IOException? = null
        all.forEachIndexed { i, a ->
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.keepAlive = true
                s.connect(InetSocketAddress(a, port), if (i < all.size - 1) 4_000 else 15_000)
                return s
            } catch (e: IOException) {
                s.close()
                last = e
            }
        }
        throw last!!
    }

    /** プロキシそのものにつなぐ */
    private fun enter(u: Upstream): Socket {
        val s = try { direct(u.host, u.port) } catch (e: IOException) { throw Refused("プロキシ「${u.name}」につながりません") }
        s.soTimeout = 30_000
        if (u.kind != ProxyKind.HTTPS) return s
        return closing(s) {
            try { tls(s, u.host, u.port, true) } catch (e: SSLException) { throw Refused("プロキシ「${u.name}」の証明書を確かめられません") }
        }
    }

    private fun via(u: Upstream, password: String, host: String, port: Int): Socket {
        val s = enter(u)
        return closing(s) {
            try {
                if (u.kind == ProxyKind.SOCKS5) socks(s, u, password, host, port) else connect(s, u, password, host, port)
            } catch (e: EOFException) {
                throw Refused("プロキシ「${u.name}」が接続を切りました")
            } catch (e: SocketTimeoutException) {
                throw Refused("プロキシ「${u.name}」が答えません")
            }
            s.soTimeout = 0
            s
        }
    }

    private fun credentials(u: Upstream, password: String) =
        if (u.user.isEmpty()) null else basic(u.user, password)

    private fun basic(user: String, password: String) = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())

    private fun connect(s: Socket, u: Upstream, password: String, host: String, port: Int) {
        val at = "${if (':' in host) "[$host]" else host}:$port"
        s.getOutputStream().write(
            ("CONNECT $at HTTP/1.1\r\nHost: $at\r\n" + credentials(u, password)?.let { "Proxy-Authorization: $it\r\n" }.orEmpty() + "\r\n").toByteArray(),
        )
        // ここから先は相手の通信なので、読みすぎないよう 1 バイトずつ読む
        when (val code = (Head.read(s.getInputStream()) ?: throw EOFException()).status) {
            in 200..299 -> {}
            407 -> throw Refused(BAD_LOGIN)
            else -> throw Refused("プロキシ「${u.name}」が断りました（HTTP $code）")
        }
    }

    private fun socks(s: Socket, u: Upstream, password: String, host: String, port: Int) {
        val input = s.getInputStream()
        val out = s.getOutputStream()
        fun read(n: Int) = ByteArray(n).also { b -> var at = 0; while (at < n) { val r = input.read(b, at, n - at); if (r < 0) throw EOFException(); at += r } }
        fun text(t: String) = t.toByteArray().let { if (it.size > 255) throw Refused("名前かパスワードが長すぎます"); byteArrayOf(it.size.toByte()) + it }
        out.write(if (u.user.isEmpty()) byteArrayOf(5, 1, 0) else byteArrayOf(5, 2, 0, 2))
        val (version, method) = read(2)
        if (version != 5.toByte()) throw Refused("「${u.name}」は SOCKS5 のプロキシではありません")
        when (method.toInt()) {
            0 -> {}
            2 -> {
                out.write(byteArrayOf(1) + text(u.user) + text(password))
                if (read(2)[1] != 0.toByte()) throw Refused(BAD_LOGIN)
            }
            else -> throw Refused(BAD_LOGIN)
        }
        // 名前はプロキシの側で引かせる。手元で引くと、どこを見ているかが手元の DNS に伝わる
        val to = Names.ip(host)?.address?.let { byteArrayOf(if (it.size == 4) 1 else 4) + it } ?: (byteArrayOf(3) + text(host))
        out.write(byteArrayOf(5, 1, 0) + to + byteArrayOf((port shr 8).toByte(), port.toByte()))
        val reply = read(4)
        if (reply[1] != 0.toByte()) throw Refused("プロキシ「${u.name}」から先につながりません（${SOCKS_ERRORS.getOrElse(reply[1] - 1) { "理由 ${reply[1]}" }}）")
        read(when (reply[3].toInt()) { 1 -> 4; 4 -> 16; 3 -> read(1)[0].toInt() and 255; else -> throw EOFException() } + 2)
    }

    private fun tls(s: Socket, host: String, port: Int, check: Boolean): SSLSocket {
        val t = tlsFor(host, check).socketFactory.createSocket(s, host, port, true) as SSLSocket
        t.startHandshake()
        // 独自の TrustManager を使うと、名前までは確かめてくれない
        if (check && !Authority.covers(t.session.peerCertificates[0] as X509Certificate, host)) throw SSLException("名前が違います")
        return t
    }

    /** リバースプロキシの名前の証明書を、求められたときに作る */
    private fun leaf(host: String) = leaves.getOrPut(host) {
        val a = authority()
        val issued = a.issue(listOf(host), 397)
        val keys = KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("k", issued.key, CharArray(0), arrayOf(issued.cert, a.cert)) }
        SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, CharArray(0)) }.keyManagers, null, null)
        }
    }

    // ---- 流す ----

    private fun pipe(client: Socket, input: InputStream, out: OutputStream, up: Socket, reply: InputStream = up.getInputStream()) {
        client.soTimeout = 0
        val back = pool.submit { flow(reply, out, client, up) }
        flow(input, up.getOutputStream(), up, client)
        runCatching { back.get() }
    }

    private fun flow(from: InputStream, to: OutputStream, sink: Socket, source: Socket) {
        try {
            val b = ByteArray(BUFFER)
            while (true) {
                val n = from.read(b)
                if (n < 0) break
                to.write(b, 0, n)
                to.flush()
            }
            // 片側だけ閉じたものは、残りを少しの間だけ待つ
            sink.shutdownOutput()
            sink.soTimeout = 30_000
        } catch (e: Exception) {
            runCatching { sink.close() }
            runCatching { source.close() }
        }
    }

    private fun copy(size: Long, from: InputStream, to: OutputStream) {
        if (size != CHUNKED) return move(from, to, size)
        while (true) {
            val line = Head.line(from) ?: throw EOFException()
            to.write("$line\r\n".toByteArray(Charsets.ISO_8859_1))
            val n = line.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw IOException("区切りが正しくありません")
            if (n > 0) { move(from, to, n + 2); continue }
            do { val t = Head.line(from) ?: throw EOFException(); to.write("$t\r\n".toByteArray(Charsets.ISO_8859_1)) } while (t.isNotEmpty())
            return to.flush()
        }
    }

    private fun move(from: InputStream, to: OutputStream, size: Long) {
        val b = ByteArray(BUFFER)
        var left = if (size == TO_END) Long.MAX_VALUE else size
        while (left > 0) {
            val n = from.read(b, 0, minOf(b.size.toLong(), left).toInt())
            if (n < 0) { if (size == TO_END) return; throw EOFException() }
            to.write(b, 0, n)
            to.flush()
            left -= n
        }
    }

    private inline fun <T> closing(s: Socket, block: () -> T): T = try { block() } catch (e: Exception) { runCatching { s.close() }; throw e }

    private class Refused(message: String) : IOException(message)

    private class Trust(private val known: () -> Authority?) : X509TrustManager {
        private val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()

        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            try {
                system.checkServerTrusted(chain, type)
            } catch (e: CertificateException) {
                val a = known() ?: throw e
                val names = chain[0].subjectAlternativeNames.orEmpty().mapNotNull { it[1] as? String }
                if (names.none { a.vouches(chain[0], it.replace("*", "x")) }) throw e
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    /** 利用者が、リバースプロキシの転送先ごとに「確かめない」を選んだときだけ使う */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private class Blind : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {}
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** サーバーがクライアント証明書を求めたときだけ使われる */
    private class Identity(private val me: Client) : X509ExtendedKeyManager() {
        private fun pick(types: Array<String>?) = if (types == null || me.key.algorithm in types) "me" else null
        override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = pick(types)
        override fun chooseEngineClientAlias(types: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?) = pick(types)
        override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf("me")
        override fun getCertificateChain(alias: String?) = me.chain
        override fun getPrivateKey(alias: String?) = me.key
        override fun getServerAliases(type: String?, issuers: Array<Principal>?): Array<String>? = null
        override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?): String? = null
    }

    private object Nowhere : OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    companion object {
        const val HEADERS = ":headers"
        private const val REWRITE_LIMIT = 16 * 1024 * 1024
        private val READABLE = setOf("identity", "gzip", "x-gzip")
        /** URL の入る、答えのヘッダー */
        private val TEXTS = listOf("Content-Security-Policy", "Content-Security-Policy-Report-Only", "Access-Control-Allow-Origin", "Link", "Refresh", "Content-Location")
        private const val BUFFER = 32 * 1024
        private const val BAD_LOGIN = "プロキシの名前かパスワードが違います"
        private val SOCKS_ERRORS = listOf("プロキシの障害", "規則で禁止", "ネットワークに届かない", "相手に届かない", "相手が拒否", "時間切れ", "対応していない命令", "対応していない種類の宛先")

        private fun random() = ByteArray(24).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        private fun context(trust: TrustManager, me: KeyManager? = null): SSLContext = SSLContext.getInstance("TLS").apply { init(me?.let { arrayOf(it) }, arrayOf(trust), null) }
    }
}

internal const val TO_END = -1L
internal const val CHUNKED = -2L

/** HTTP/1.1 の最初の行とヘッダー */
internal class Head(var line: String, val headers: MutableList<Pair<String, String>>) {
    val method get() = line.substringBefore(' ')
    val target get() = line.substringAfter(' ').substringBefore(' ')
    val status get() = line.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("HTTP の応答ではありません")

    operator fun get(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
    operator fun set(name: String, value: String) { drop(name); headers += name to value }
    fun drop(vararg names: String) { headers.removeAll { h -> names.any { it.equals(h.first, true) } } }
    fun lists(name: String, item: String) = headers.any { h -> h.first.equals(name, true) && h.second.split(',').any { it.trim().equals(item, true) } }

    /** 続く中身の長さ */
    fun body(response: Boolean): Long {
        if (lists("Transfer-Encoding", "chunked")) return CHUNKED
        val sizes = headers.filter { it.first.equals("Content-Length", true) }.map { it.second.trim() }.distinct()
        if (sizes.isEmpty()) return if (response) TO_END else 0
        return sizes.singleOrNull()?.toLongOrNull()?.takeIf { it >= 0 } ?: throw IOException("長さが正しくありません")
    }

    /** この接続だけに関わるヘッダーを除く */
    fun hopByHop() {
        val named = headers.filter { it.first.equals("Connection", true) }.flatMap { it.second.split(',') }.map { it.trim() }
        drop("Connection", "Keep-Alive", "Proxy-Connection", "Proxy-Authorization", "Proxy-Authenticate", "Upgrade", *named.toTypedArray())
    }

    fun bytes() = (line + "\r\n" + headers.joinToString("") { "${it.first}: ${it.second}\r\n" } + "\r\n").toByteArray(Charsets.ISO_8859_1)

    companion object {
        private const val LIMIT = 256 * 1024

        fun line(input: InputStream): String? {
            val b = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return if (b.isEmpty()) null else throw EOFException()
                if (c == '\n'.code) return b.removeSuffix("\r").toString()
                if (b.length >= LIMIT) throw IOException("ヘッダーが大きすぎます")
                b.append(c.toChar())
            }
        }

        fun read(input: InputStream): Head? {
            val first = line(input) ?: return null
            val headers = mutableListOf<Pair<String, String>>()
            var size = first.length
            while (true) {
                val l = line(input) ?: throw EOFException()
                if (l.isEmpty()) return Head(first, headers)
                size += l.length
                if (size > LIMIT || ':' !in l) throw IOException("ヘッダーが正しくありません")
                headers += l.substringBefore(':').trim() to l.substringAfter(':').trim()
            }
        }
    }
}
