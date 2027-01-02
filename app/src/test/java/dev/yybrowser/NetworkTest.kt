package dev.yybrowser

import dev.yybrowser.data.ClientCert
import dev.yybrowser.data.DnsRecord
import dev.yybrowser.data.HeaderLines
import dev.yybrowser.data.Names
import dev.yybrowser.data.Network
import dev.yybrowser.data.Network.Companion.DIRECT
import dev.yybrowser.data.ProxyKind
import dev.yybrowser.data.ReverseRoute
import dev.yybrowser.data.Upstream
import dev.yybrowser.net.Authority
import dev.yybrowser.net.CHUNKED
import dev.yybrowser.net.Client
import dev.yybrowser.net.Head
import dev.yybrowser.net.Relay
import dev.yybrowser.net.Rewriter
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTest {
    private val open = CopyOnWriteArrayList<AutoCloseable>()

    @After
    fun close() = open.forEach { runCatching { it.close() } }

    private fun listen(serve: (Socket) -> Unit): Int {
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        open += s
        thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; thread(isDaemon = true) { c.use { runCatching { serve(it) } } } } }
        return s.localPort
    }

    /** 届いた要求を記録し、決まった答えを返すサーバー */
    private class Seen(val head: Head, val body: String)
    private val seen = CopyOnWriteArrayList<Seen>()

    private fun web(answer: (Head) -> String = { "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok" }) = listen { c ->
        val i = c.getInputStream()
        val h = Head.read(i)!!
        seen += Seen(h, body(h, i))
        c.getOutputStream().write(answer(h).toByteArray())
    }

    private fun exact(i: InputStream, n: Int) = ByteArray(n).also { b -> var at = 0; while (at < n) { val r = i.read(b, at, n - at); check(r > 0); at += r } }

    private fun body(h: Head, i: InputStream, response: Boolean = false): String = when (val n = h.body(response)) {
        CHUNKED -> buildString {
            while (true) {
                val size = Head.line(i)!!.toInt(16)
                append(exact(i, size).decodeToString())
                Head.line(i)
                if (size == 0) break
            }
        }
        -1L -> i.readBytes().decodeToString()
        else -> exact(i, n.toInt()).decodeToString()
    }

    private val problems = CopyOnWriteArrayList<String>()
    private val ca by lazy { Authority.create() }

    private fun relay(net: Network, password: String = "", secrets: Map<String, String> = emptyMap(), client: (String) -> Client? = { null }) = Relay({ net }, { secrets[it] ?: password.takeIf { _ -> ":" !in it }.orEmpty() }, { ca }, { ca }, { problems += it }, client).also { open += AutoCloseable(it::close) }

    private fun Relay.login(space: String) = "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("$space:$token".toByteArray()) + "\r\n"

    private fun Relay.dial() = Socket("127.0.0.1", port).also { it.soTimeout = 10_000; open += it }

    private fun Socket.ask(text: String): Pair<Head, String> {
        getOutputStream().write(text.toByteArray())
        val h = Head.read(getInputStream())!!
        return h to if (text.startsWith("CONNECT") && h.status == 200) "" else body(h, getInputStream(), true)
    }

    @Test
    fun names() {
        assertEquals("app.home.test", Names.clean(" App.Home.Test. "))
        assertEquals("xn--wgv71a.test", Names.clean("日本.test"))
        for (bad in listOf("", "nas", "a b.test", "localhost", "a.localhost", "1.2.3.4", "a..test", "-a.test", "*.a.test")) assertNull(bad, Names.clean(bad))
        assertEquals("*.home.test", Names.clean("*.home.test", wildcard = true))
        assertEquals("*.lan", Names.clean("*.lan", wildcard = true))
        assertTrue(Names.matches("a.b.lan", "*.lan"))
        assertFalse(Names.matches("lan", "*.lan"))
        assertFalse(Names.matches("xlan", "*.lan"))
        assertNull(Names.ip("256.1.1.1"))
        assertNull(Names.ip("example.com"))
        for (a in listOf("10.1.2.3", "172.31.0.1", "192.168.0.1", "100.64.0.1", "127.0.0.1", "169.254.1.1", "::1", "fe80::1", "fd00::1")) assertTrue(a, Names.local(Names.ip(a)!!))
        for (a in listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700::1")) assertFalse(a, Names.local(Names.ip(a)!!))
        assertEquals("http://192.168.1.10:3000", Names.target("192.168.1.10:3000"))
        for (bad in listOf("ftp://a.test", "http://", "http://a.test/?x", "http://u@a.test")) assertNull(bad, Names.target(bad))
        assertEquals("[::1]:8080", Names.authority("http://[::1]:8080/")!!.name)
    }

    @Test
    fun choosesProxy() {
        val net = Network(
            browser = "all", spaces = mapOf("group-a" to "work", "private" to DIRECT),
            sites = mapOf("example.com" to "site", "img.example.com" to DIRECT, "10.0.0.5" to "site"),
            dns = listOf(DnsRecord("nas.test", "192.168.1.5"), DnsRecord("pub.test", "8.8.8.8"), DnsRecord("*.test", "10.0.0.9"), DnsRecord("*.b.test", "10.0.0.8")),
        )
        assertEquals("all", net.choose("normal", "other.net"))
        assertEquals("work", net.choose("group-a", "other.net"))
        assertEquals(DIRECT, net.choose("private", "other.net"))
        assertEquals("site", net.choose("private", "www.example.com"))
        assertEquals(DIRECT, net.choose("group-a", "x.img.example.com"))
        // 家の中はサイトとして指定したときだけ
        assertEquals(DIRECT, net.choose("normal", "192.168.1.1"))
        assertEquals(DIRECT, net.choose("normal", "nas.test"))
        assertEquals("all", net.choose("normal", "pub.test"))
        assertEquals("site", net.choose("normal", "10.0.0.5"))
        assertEquals("10.0.0.9", net.address("x.test"))
        assertEquals("10.0.0.8", net.address("x.b.test"))
        assertEquals("192.168.1.5", net.address("nas.test"))
        assertNull(net.relayed)
        assertTrue(net.covers("any.net"))
        // 何も設定しなければ、中継を通さない
        assertEquals(emptySet<String>(), Network().relayed)
        assertEquals(emptySet<String>(), Network(sites = mapOf("a.com" to DIRECT), spaces = mapOf("x" to DIRECT)).relayed)
        val some = Network(dns = listOf(DnsRecord("*.n.test", "10.0.0.1")), routes = listOf(ReverseRoute("1", "r.test", target = "http://h")))
        assertEquals(setOf("*.n.test", "r.test"), some.relayed)
        assertFalse(some.covers("b.com"))
        assertTrue(some.covers("x.n.test"))
        // サイト別だけでも、そのページはどこからでも読み込む
        assertNull(Network(sites = mapOf("a.com" to "p")).relayed)
        // 表示しているページのものに合わせる
        assertEquals("site", net.choose("normal", "cdn.net", "www.example.com"))
        assertEquals(DIRECT, net.choose("group-a", "cdn.net", "img.example.com"))
        assertEquals("work", net.choose("group-a", "cdn.net", "other.net"))
        assertEquals("site", net.choose("normal", "example.com", "other.net"))
        assertEquals(DIRECT, net.choose("normal", "192.168.1.1", "example.com"))
        val two = Network(sites = mapOf("a.com" to "a", "b.com" to "b"))
        assertEquals("a", two.choose("x", "b.com", "a.com"))
        // 転送で移った先は、その設定を使う
        assertEquals("b", two.choose("x", "b.com", "a.com", sure = false))
        assertEquals("a", two.choose("x", "c.com", "a.com", sure = false))
    }

    @Test
    fun mapsPaths() {
        fun r(path: String, target: String) = ReverseRoute("1", "a.test", path, target)
        assertEquals("/x?q=1", r("/", "http://h:1").outward("/x?q=1"))
        assertEquals("/api/x", r("/api", "http://h:1").outward("/api/x"))
        assertEquals("/x", r("/api", "http://h:1/").outward("/api/x"))
        assertEquals("/?q", r("/api", "http://h:1/").outward("/api?q"))
        assertEquals("/app/x", r("/", "http://h:1/app/").outward("/x"))
        assertEquals("/api/login", r("/api", "http://h:1/").inward("/login"))
        assertEquals("/api/login", r("/api", "http://h:1/").inward("/api/login"))
        assertEquals("/login", r("/", "http://h:1/app").inward("/app/login"))
        assertEquals("/other", r("/", "http://h:1/app").inward("/other"))
        assertFalse(r("/api", "http://h:1").matches("/apix"))
        val net = Network(routes = listOf(r("/", "http://h:1"), r("/api/", "http://h:2"), r("/api/v2", "http://h:3").copy(enabled = false)))
        assertEquals("http://h:2", net.route("a.test", "/api/v2/x")!!.target)
        assertEquals("http://h:1", net.route("a.test", "/")!!.target)
        assertNull(net.route("b.test", "/"))
    }

    @Test
    fun certificates() {
        val a = Authority.decode(ca.encode())
        val c = a.issue(listOf("*.home.test", "192.168.1.5", "fd00::1"), 397).cert
        assertTrue(a.vouches(c, "nas.home.test"))
        assertTrue(a.vouches(c, "192.168.1.5"))
        assertTrue(a.vouches(c, "fd00::1"))
        for (bad in listOf("home.test", "a.b.home.test", "192.168.1.6", "example.com")) assertFalse(bad, a.vouches(c, bad))
        assertFalse(Authority.create().vouches(c, "nas.home.test"))
        assertFalse("証明局そのものはサーバーの証明書ではない", a.vouches(a.cert, "nas.home.test"))
        assertFalse("期限切れ", a.vouches(a.issue(listOf("a.test"), 0).cert, "a.test"))
        assertEquals(0, a.cert.basicConstraints)
        // openssl などで確かめたいときのために書き出せる
        System.getProperty("pem.out")?.let { java.io.File(it).writeText(Authority.pem(c) + Authority.pem(a.cert)) }
    }

    @Test
    fun refusesStrangers() {
        val port = web()
        val r = relay(Network(browser = DIRECT))
        val get = "GET http://127.0.0.1:$port/ HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n"
        val (h) = r.dial().ask("$get\r\n")
        assertEquals(407, h.status)
        assertTrue(h["Proxy-Authenticate"]!!.contains(r.realm))
        assertEquals(407, r.dial().ask(get + "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("normal:x".toByteArray()) + "\r\n\r\n").first.status)
        assertEquals(407, r.dial().ask("CONNECT 127.0.0.1:$port HTTP/1.1\r\n\r\n").first.status)
        assertTrue(seen.isEmpty())
        // 断られた接続で、名乗り直せる
        r.dial().let { s ->
            assertEquals(407, s.ask("CONNECT 127.0.0.1:$port HTTP/1.1\r\n\r\n").first.status)
            assertEquals(200, s.ask("CONNECT 127.0.0.1:$port HTTP/1.1\r\n" + r.login("normal") + "\r\n").first.status)
        }
        // 同じ接続で続けて求められる。中継への認証は、サーバーに渡さない
        val s = r.dial()
        repeat(2) { assertEquals("ok", s.ask(get + r.login("normal") + "\r\n").second) }
        assertEquals(2, seen.size)
        assertNull(seen[0].head["Proxy-Authorization"])
        assertEquals("GET / HTTP/1.1", seen[0].head.line)
    }

    @Test
    fun usesDnsAndBodies() {
        val port = web { h -> if (h.method == "HEAD") "HTTP/1.1 200 OK\r\nContent-Length: 99\r\n\r\n" else "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;x=y\r\nde\r\n0\r\n\r\n".replace(";x=y", "") }
        val r = relay(Network(dns = listOf(DnsRecord("nas.test", "127.0.0.1"))))
        val s = r.dial()
        fun start(m: String) = "$m http://nas.test:$port/p HTTP/1.1\r\nHost: nas.test:$port\r\n" + r.login("normal")
        assertEquals("abcde", s.ask(start("POST") + "Content-Length: 4\r\n\r\nbody").second)
        assertEquals("abcde", s.ask(start("POST") + "Transfer-Encoding: chunked\r\n\r\n2\r\nhi\r\n0\r\n\r\n").second)
        assertEquals(listOf("body", "hi"), seen.map { it.body })
        s.getOutputStream().write((start("HEAD") + "\r\n").toByteArray())
        assertEquals("99", Head.read(s.getInputStream())!!["Content-Length"])
        assertEquals("nas.test:$port", s.ask(start("GET") + "\r\n").let { seen.last().head["Host"] })
        val (h, text) = r.dial().ask("GET http://no-such-name.invalid/ HTTP/1.1\r\n" + r.login("normal") + "\r\n")
        assertEquals(502, h.status)
        assertTrue(text, "名前が見つかりません" in text)
        assertEquals(1, problems.size)
    }

    private fun Socket.secure(r: Relay, host: String) = (r.tlsFor(host).socketFactory.createSocket(this, host, 443, true) as SSLSocket).apply { startHandshake() }

    @Test
    fun reverseProxy() {
        val port = web { h -> when (h.target) {
            "/login" -> "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${h["Host"]!!.substringAfter(':')}/home\r\nSet-Cookie: a=1; Domain=127.0.0.1; Path=/; HttpOnly\r\nContent-Length: 0\r\n\r\n"
            "/old" -> "HTTP/1.0 200 OK\r\n\r\nuntil end"
            else -> "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
        } }
        val r = relay(Network(routes = listOf(
            ReverseRoute("1", "app.test", "/api", "http://127.0.0.1:$port/"),
            ReverseRoute("2", "keep.test", "/", "http://127.0.0.1:$port", keepHost = true),
        )))
        fun enter(host: String) = r.dial().also { assertEquals(200, it.ask("CONNECT $host:443 HTTP/1.1\r\n" + r.login("private") + "\r\n").first.status) }.secure(r, host)
        val s = enter("app.test")
        assertTrue(ca.vouches(s.session.peerCertificates[0] as java.security.cert.X509Certificate, "app.test"))
        val (h) = s.ask("GET /api/login HTTP/1.1\r\nHost: app.test\r\nOrigin: https://app.test\r\nReferer: https://app.test/api/x\r\n\r\n")
        assertEquals("https://app.test/api/home", h["Location"])
        assertEquals("a=1; Path=/api/; HttpOnly", h["Set-Cookie"])
        seen.last().head.let {
            assertEquals("/login", it.target)
            assertEquals("127.0.0.1:$port", it["Host"])
            assertEquals("http://127.0.0.1:$port", it["Origin"])
            assertEquals("http://127.0.0.1:$port/x", it["Referer"])
            assertEquals("app.test", it["X-Forwarded-Host"])
            assertEquals("https", it["X-Forwarded-Proto"])
        }
        // 同じ接続で続ける。終わりまで読む答えの後は閉じる
        val (old, text) = s.ask("GET /api/old HTTP/1.1\r\nHost: app.test\r\n\r\n")
        assertEquals("untilend" to "close", text.replace(" ", "") to old["Connection"])
        assertEquals(404, enter("app.test").ask("GET /other HTTP/1.1\r\nHost: app.test\r\n\r\n").first.status)
        enter("keep.test").ask("GET / HTTP/1.1\r\nHost: keep.test\r\n\r\n")
        assertEquals("keep.test", seen.last().head["Host"])
        // http でも開ける
        r.dial().ask("GET http://keep.test/x HTTP/1.1\r\nHost: keep.test\r\n" + r.login("private") + "\r\n")
        assertEquals("http", seen.last().head["X-Forwarded-Proto"])
    }

    @Test
    fun webSocket() {
        val port = listen { c ->
            val h = Head.read(c.getInputStream())!!
            check(h["Upgrade"] == "websocket" && h.lists("Connection", "upgrade"))
            c.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\nhello".toByteArray())
            c.getOutputStream().write(exact(c.getInputStream(), 4))
        }
        val r = relay(Network(routes = listOf(ReverseRoute("1", "ws.test", target = "http://127.0.0.1:$port"))))
        val s = r.dial()
        s.ask("CONNECT ws.test:443 HTTP/1.1\r\n" + r.login("normal") + "\r\n")
        val t = s.secure(r, "ws.test")
        t.outputStream.write("GET / HTTP/1.1\r\nHost: ws.test\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\nping".toByteArray())
        assertEquals(101, Head.read(t.inputStream)!!.status)
        assertEquals("helloping", exact(t.inputStream, 9).decodeToString())
    }

    /** SOCKS5 のプロキシ。求められた宛先を記録し、どれも [port] につなぐ */
    private val asked = CopyOnWriteArrayList<String>()

    private fun socks(port: Int, login: String?) = listen { c ->
        val i = c.getInputStream(); val o = c.getOutputStream()
        val n = exact(i, 2)[1]
        val methods = exact(i, n.toInt())
        if (login != null) {
            check(2.toByte() in methods)
            o.write(byteArrayOf(5, 2))
            exact(i, 1)
            fun part() = exact(i, exact(i, 1)[0].toInt()).decodeToString()
            val ok = "${part()}:${part()}" == login
            o.write(byteArrayOf(1, if (ok) 0 else 1))
            if (!ok) return@listen
        } else o.write(byteArrayOf(5, 0))
        val kind = exact(i, 4)[3]
        val host = if (kind == 3.toByte()) exact(i, exact(i, 1)[0].toInt()).decodeToString() else InetAddress.getByAddress(exact(i, 4)).hostAddress
        val at = exact(i, 2).let { ((it[0].toInt() and 255) shl 8) or (it[1].toInt() and 255) }
        asked += "$host:$at"
        o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        join(c, port)
    }

    private fun join(c: Socket, port: Int) = Socket("127.0.0.1", port).use { up ->
        thread(isDaemon = true) { runCatching { c.getInputStream().copyTo(up.getOutputStream()) } }
        up.getInputStream().copyTo(c.getOutputStream())
    }

    @Test
    fun socksProxy() {
        val port = socks(web(), "me:秘密")
        val u = Upstream("s", "社", ProxyKind.SOCKS5, "127.0.0.1", port, "me")
        val net = Network(listOf(u), spaces = mapOf("group-a" to "s"), dns = listOf(DnsRecord("pub.test", "8.8.8.8")))
        val r = relay(net, "秘密")
        fun get(space: String, host: String, r: Relay) = r.dial().ask("GET http://$host/ HTTP/1.1\r\nHost: $host\r\n" + r.login(space) + "\r\n")
        // 名前は手元で引かず、プロキシに渡す
        assertEquals("ok", get("group-a", "hidden.invalid", r).second)
        get("group-a", "pub.test", r)
        assertEquals(listOf("hidden.invalid:80", "8.8.8.8:80"), asked.toList())
        // ほかのグループは通らない
        assertEquals(502, get("normal", "hidden.invalid", r).first.status)
        val (h, text) = get("group-a", "hidden.invalid", relay(net, "違う"))
        assertEquals(502, h.status)
        assertTrue(text, "パスワードが違います" in text)
        // 設定が見つからないときに、直接つながない
        assertEquals(502, get("group-a", "127.0.0.1:${web()}", relay(net.copy(proxies = emptyList(), sites = mapOf("127.0.0.1" to "gone")))).first.status)
        assertEquals(2, asked.size)
    }

    @Test
    fun httpProxy() {
        val origin = web()
        val port = listen { c ->
            val h = Head.read(c.getInputStream())!!
            val good = h["Proxy-Authorization"] == "Basic " + Base64.getEncoder().encodeToString("me:pw".toByteArray())
            asked += h.line.substringBeforeLast(' ')
            when {
                !good -> c.getOutputStream().write("HTTP/1.1 407 No\r\nProxy-Authenticate: Basic realm=\"x\"\r\nContent-Length: 0\r\n\r\n".toByteArray())
                h.method == "CONNECT" -> { c.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); join(c, origin) }
                else -> c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nvia".toByteArray())
            }
        }
        val net = Network(listOf(Upstream("h", "社", ProxyKind.HTTP, "127.0.0.1", port, "me")), browser = "h")
        val r = relay(net, "pw")
        assertEquals("via", r.dial().ask("GET http://site.invalid/a?b HTTP/1.1\r\nHost: site.invalid\r\n" + r.login("x") + "\r\n").second)
        val s = r.dial()
        assertEquals(200, s.ask("CONNECT site.invalid:443 HTTP/1.1\r\n" + r.login("x") + "\r\n").first.status)
        assertEquals("ok", s.ask("GET / HTTP/1.1\r\n\r\n").second)
        assertEquals(listOf("GET http://site.invalid/a?b", "CONNECT site.invalid:443"), asked.toList())
        // プロキシの 407 を WebView に渡すと、中継への認証と取り違える
        val bad = relay(net, "no")
        assertEquals(502, bad.dial().ask("GET http://site.invalid/ HTTP/1.1\r\n" + bad.login("x") + "\r\n").first.status)
        assertEquals(502, bad.dial().ask("CONNECT site.invalid:443 HTTP/1.1\r\n" + bad.login("x") + "\r\n").first.status)
        assertEquals(2, problems.size)
        assertNotNull(problems.firstOrNull { "パスワードが違います" in it })
    }

    @Test
    fun wildcardRoutes() {
        val net = Network(
            dns = listOf(DnsRecord("nas.home.test", "10.0.0.1")),
            routes = listOf(
                ReverseRoute("1", "*.home.test", target = "http://*.lan:8080/x"), ReverseRoute("2", "app.home.test", "/a", "http://h"), ReverseRoute("3", "*.b.home.test", target = "http://b"),
            ),
        )
        assertEquals("http://pc.lan:8080/x", net.route("pc.home.test", "/")!!.target)
        assertEquals("pc.home.test", net.route("pc.home.test", "/")!!.host)
        assertEquals("http://b", net.route("x.b.home.test", "/")!!.target)
        assertEquals("細かい名前だけを見る", null, net.route("app.home.test", "/"))
        assertFalse("DNS のほうが細かい", net.hosts("nas.home.test"))
        assertFalse(net.hosts("home.test"))
        assertEquals("http://*.lan:80", Names.target("*.lan:80", wildcard = true))
        for (bad in listOf("*.*.lan", "http://a/*")) assertNull(bad, Names.target(bad, wildcard = true))
        assertNull(Names.target("*.lan"))
        assertEquals(listOf("A" to "b: c", "D" to ""), HeaderLines.parse("A: b: c\n\n D:"))
        for (bad in listOf("a", "a b: c", "Host: x", "content-length: 1", "a: あ")) assertNull(bad, HeaderLines.parse(bad))
    }

    @Test
    fun rewritesText() {
        fun on(path: String, target: String, vararg more: ReverseRoute): Rewriter {
            val r = ReverseRoute("1", "app.test", path, target)
            return Rewriter(Network(routes = listOf(r) + more), Names.authority("https://app.test")!!, r)
        }
        val root = on("/", "http://10.0.0.5:3000", ReverseRoute("2", "api.test", target = "http://10.0.0.5:4000"))
        fun js(t: String) = root.rewrite(t, Rewriter.Kind.SCRIPT)
        assertEquals("fetch('https://app.test/api?x=http://else.test/')", js("fetch('http://10.0.0.5:3000/api?x=http://else.test/')"))
        assertEquals("""{"u":"https:\/\/app.test\/a","w":"wss://app.test/s"}""", js("""{"u":"http:\/\/10.0.0.5:3000\/a","w":"ws://10.0.0.5:3000/s"}"""))
        assertEquals("\"https://api.test/v1\" \"//app.test/x\"", js("\"http://10.0.0.5:4000/v1\" \"//10.0.0.5:3000/x\""))
        // 別のポート・別の名前・似た名前は変えない
        for (same in listOf("http://10.0.0.5/", "http://10.0.0.5:30001/", "https://10.0.0.5:3000/", "http://10.0.0.5:3000.evil.test/", "a // 10.0.0.5", "x = a/b; '/'.split('/')")) assertEquals(same, js(same))
        val sub = on("/app", "http://10.0.0.5/", ReverseRoute("2", "app.test", "/api", "http://10.0.0.6"))
        val html = """<base href="/"><link rel=stylesheet href=/s.css integrity="sha384-x"><script src="https://cdn.test/a.js" integrity="sha384-y"></script><a href='/p?q=1#r'>/p</a><a href="//cdn.test/">x</a><a href="/app/ok"></a><a href="/api/v"></a><img srcset="/a.png 1x, /b.png 2x"><p style="background:url('/c.png')"><script type=module>import a from "/m.js";x="/"</script>"""
        assertEquals(
            """<base href="/app/"><link rel=stylesheet href=/app/s.css><script src="https://cdn.test/a.js" integrity="sha384-y"></script><a href='/app/p?q=1#r'>/p</a><a href="//cdn.test/">x</a><a href="/app/ok"></a><a href="/api/v"></a><img srcset="/app/a.png 1x, /app/b.png 2x"><p style="background:url('/app/c.png')"><script type=module>import a from "/app/m.js";x="/"</script>""",
            sub.rewrite(html, Rewriter.Kind.HTML),
        )
        assertEquals("@import '/app/x.css';a{b:url(/app/y)}", sub.rewrite("@import '/x.css';a{b:url(/y)}", Rewriter.Kind.CSS))
        assertEquals("https://app.test/app/x https://app.test/app/", sub.absolute("http://10.0.0.5/x http://10.0.0.5"))
        // 転送先が自分の場所を知っているときは、二重にしない
        assertEquals("""<a href="/app/x">""", on("/app", "http://10.0.0.5").rewrite("""<a href="/app/x">""", Rewriter.Kind.HTML))
        assertEquals("""<a href="/x"><a href="/z">""", on("/", "http://10.0.0.5/ui").rewrite("""<a href="/ui/x"><a href="/z">""", Rewriter.Kind.HTML))
    }

    @Test
    fun rewritesBodies() {
        lateinit var me: String
        val long = "日本語 ".repeat(3000)
        val port = listen { c ->
            while (true) {
                val h = Head.read(c.getInputStream()) ?: return@listen
                seen += Seen(h, body(h, c.getInputStream()))
                val page = "<a href=\"$me/a\">$long</a>".toByteArray()
                val (head, bytes) = when (h.target) {
                    "/gzip" -> "Content-Encoding: gzip\r\nContent-Security-Policy: img-src $me\r\n" to java.io.ByteArrayOutputStream().also { java.util.zip.GZIPOutputStream(it).use { z -> z.write(page) } }.toByteArray()
                    "/png" -> return@listen c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${me.length}\r\n\r\n$me".toByteArray())
                    "/big" -> "" to ByteArray(17 * 1024 * 1024) { 'x'.code.toByte() }
                    else -> "" to page
                }
                val o = c.getOutputStream()
                o.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n$head".toByteArray())
                if (h.target == "/chunk") {
                    o.write("Transfer-Encoding: chunked\r\n\r\n".toByteArray())
                    bytes.toList().chunked(1000).forEach { o.write("${it.size.toString(16)}\r\n".toByteArray() + it.toByteArray() + "\r\n".toByteArray()) }
                    o.write("0\r\n\r\n".toByteArray())
                } else o.write("Content-Length: ${bytes.size}\r\n\r\n".toByteArray() + bytes)
            }
        }
        me = "http://127.0.0.1:$port"
        val r = relay(Network(routes = listOf(ReverseRoute("1", "app.test", target = me), ReverseRoute("2", "raw.test", target = me, rewrite = false), ReverseRoute("3", "sub.test", "/in", "$me/"))))
        val s = r.dial()
        fun get(path: String, host: String = "app.test", more: String = "") = s.ask("GET http://$host$path HTTP/1.1\r\nHost: $host\r\nAccept-Encoding: gzip, br\r\n$more" + r.login("x") + "\r\n")
        val good = "<a href=\"http://app.test/a\">$long</a>"
        for (p in listOf("/plain", "/chunk", "/gzip", "/plain")) get(p).let { (h, t) -> assertEquals(p, good, t); assertNull(h["Content-Encoding"]); if (p == "/gzip") assertEquals("img-src http://app.test", h["Content-Security-Policy"]) }
        assertEquals("gzip", seen.last().head["Accept-Encoding"])
        get("/big").let { (h, t) -> assertEquals("chunked", h["Transfer-Encoding"]); assertEquals(17 * 1024 * 1024, t.length) }
        assertTrue(get("/plain", "raw.test").second.contains(me))
        // 直せなかった「/…」は、求めたページの転送に送り直す
        get("/late.css", "sub.test", "Referer: http://sub.test/in/page\r\n").let { (h) -> assertEquals(307, h.status); assertEquals("/in/late.css", h["Location"]) }
        assertEquals(me, get("/png").second)
        assertEquals(404, r.dial().ask("GET http://sub.test/x HTTP/1.1\r\n" + r.login("x") + "\r\n").first.status)
    }

    /** リバースプロキシの転送先が、クライアント証明書を求めるとき */
    @Test
    fun clientCertificates() {
        val mine = ca.issue(listOf("me.test"), 30)
        val pem = (Authority.pem(mine.cert) + Authority.pem(mine.key)).toByteArray()
        val store = java.security.KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("k", mine.key, "pw".toCharArray(), arrayOf(mine.cert)) }
        val p12 = java.io.ByteArrayOutputStream().also { store.store(it, "pw".toCharArray()) }.toByteArray()
        val c = Client.decode(Client.read(p12, "pw").encode())
        assertEquals("me.test", c.name)
        assertArrayEquals(mine.cert.encoded, Client.read(pem, "").chain[0].encoded)
        for ((file, pass) in listOf(p12 to "no", ByteArray(9) to "", Authority.pem(mine.cert).toByteArray() to "", (Authority.pem(mine.cert) + Authority.pem(ca.issue(listOf("x.test"), 1).key)).toByteArray() to "")) {
            assertTrue(runCatching { Client.read(file, pass) }.exceptionOrNull() is java.io.IOException)
        }
        val net = Network(clients = listOf(ClientCert("1", "a.test", "", 0), ClientCert("2", "b.a.test", "", 0)))
        assertEquals(listOf("1", "2", null), listOf("x.a.test", "b.a.test", "xa.test").map { net.client(it)?.id })

        // クライアント証明書を必ず求める https のサーバー
        val server = ca.issue(listOf("127.0.0.1"), 30)
        val keys = java.security.KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("k", server.key, CharArray(0), arrayOf(server.cert)) }
        val anchors = java.security.KeyStore.getInstance("PKCS12").apply { load(null); setCertificateEntry("ca", ca.cert) }
        val tls = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(
                javax.net.ssl.KeyManagerFactory.getInstance("SunX509").apply { init(keys, CharArray(0)) }.keyManagers,
                // 用途の欄までは見ない
                arrayOf(object : javax.net.ssl.X509TrustManager {
                    override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, type: String) = chain[0].verify(anchors.getCertificate("ca").publicKey)
                    override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, type: String) {}
                    override fun getAcceptedIssuers() = arrayOf(ca.cert)
                }), null,
            )
        }
        val port = listen { s ->
            val t = tls.socketFactory.createSocket(s, "x", 1, true) as SSLSocket
            t.useClientMode = false
            t.needClientAuth = true
            Head.read(t.inputStream)
            val name = (t.session.peerCertificates[0] as java.security.cert.X509Certificate).subjectX500Principal.name
            t.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: ${name.length}\r\n\r\n$name".toByteArray())
        }
        val route = Network(routes = listOf(ReverseRoute("1", "app.test", target = "https://127.0.0.1:$port")))
        for (n in listOf(route, route.copy(routes = route.routes.map { it.copy(insecure = true) }))) {
            val r = relay(n) { if (it == "127.0.0.1") c else null }
            assertEquals("CN=me.test", r.dial().ask("GET http://app.test/ HTTP/1.1\r\n" + r.login("x") + "\r\n").second)
        }
        val without = relay(route)
        assertEquals(502, without.dial().ask("GET http://app.test/ HTTP/1.1\r\n" + without.login("x") + "\r\n").first.status)
    }

    @Test
    fun signsRequests() {
        val port = web { "HTTP/1.1 200 OK\r\nX-Frame-Options: DENY\r\nContent-Length: 2\r\n\r\nok" }
        val r = relay(
            Network(routes = listOf(ReverseRoute("1", "app.test", target = "http://127.0.0.1:$port", user = "me", reply = "X-Frame-Options:\nX-New: 1"))),
            secrets = mapOf("1" to "pw", "1:headers" to "X-Key: abc\nUser-Agent:"),
        )
        fun get(more: String) = r.dial().ask("GET http://app.test/ HTTP/1.1\r\nHost: app.test\r\nUser-Agent: z\r\n$more" + r.login("x") + "\r\n").first.also { assertEquals(200, it.status) }
        val basic = "Basic " + Base64.getEncoder().encodeToString("me:pw".toByteArray())
        fun sent() = seen.last().head.let { it["Authorization"] to it["X-Key"] }
        get("").let { assertNull(it["X-Frame-Options"]); assertEquals("1", it["X-New"]) }
        assertEquals(basic to "abc", sent())
        assertNull(seen.last().head["User-Agent"])
        get("Authorization: Bearer t\r\n")
        assertEquals("Bearer t" to "abc", sent())
        // よそのサイトのページからの要求には付けない
        for (foreign in listOf("Sec-Fetch-Site: cross-site\r\nSec-Fetch-Mode: no-cors\r\n", "Origin: http://evil.test\r\n", "Origin: null\r\n", "Sec-Fetch-Site: cross-site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: iframe\r\n")) {
            get(foreign)
            assertEquals(foreign, null to null, sent())
        }
        get("Sec-Fetch-Site: cross-site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\n")
        assertEquals(basic to "abc", sent())
    }

    /** 同じ画像のドメインでも、表示しているページごとのプロキシを通す */
    @Test
    fun followsPage() {
        val origin = web { "HTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nx" }
        fun proxy(name: String) = listen { c ->
            val h = Head.read(c.getInputStream())!!
            asked += "$name ${h.target}"
            c.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            join(c, origin)
        }
        val r = relay(Network(
            listOf("a", "b").map { Upstream(it, it, ProxyKind.HTTP, "127.0.0.1", proxy(it)) }, sites = mapOf("a.test" to "a", "b.test" to "b"),
        ))
        fun connect(name: String) = r.dial().also { assertEquals(200, it.ask("CONNECT cdn.invalid:443 HTTP/1.1\r\n" + r.login(name) + "\r\n").first.status) }
        r.expect("x", "a.test", "cdn.invalid")
        val a = connect("x")
        r.expect("x", "a.test", "cdn.invalid")
        assertEquals("同じページなら切らない", "x", a.ask("GET / HTTP/1.1\r\n\r\n").second)
        val other = connect("y|a.test")
        r.expect("x", "b.test", "cdn.invalid")
        assertTrue("別のプロキシのものは切る", runCatching { a.getInputStream().read() }.getOrDefault(-1) == -1)
        connect("x")
        // アプリ自身の通信は、名乗ったページに従い、ほかのページに切られない
        connect("x|a.test")
        assertEquals("x", other.ask("GET / HTTP/1.1\r\n\r\n").second)
        // 分からないときは、最後に見せたページに合わせる
        r.show("z", "b.test")
        connect("z")
        assertEquals(listOf("a", "a", "b", "a", "b").map { "$it cdn.invalid:443" }, asked.toList())
    }

    /** 転送先との接続も使い回し、相手が閉じていれば、GET だけをつなぎ直して送る */
    @Test
    fun reusesUpstream() {
        val links = java.util.concurrent.atomic.AtomicInteger()
        val port = listen { c ->
            val n = links.incrementAndGet()
            repeat(3) {
                val h = Head.read(c.getInputStream()) ?: return@listen
                body(h, c.getInputStream())
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\n$n".toByteArray())
            }
        }
        val r = relay(Network())
        val s = r.dial()
        fun ask(m: String, more: String = "") = s.ask("$m http://127.0.0.1:$port/ HTTP/1.1\r\nHost: x\r\n" + r.login("x") + more + "\r\n" + if (more.isEmpty()) "" else "b").second
        // 3 回で閉じられる
        assertEquals(listOf("1", "1", "1", "2", "2"), List(5) { ask("GET") })
        assertEquals("3", ask("POST", "Content-Length: 1\r\n"))
        assertEquals("3", ask("GET"))
    }

    @Test
    fun dropsOldConnections() {
        val port = listen { it.getInputStream().read() }
        val r = relay(Network())
        val s = r.dial()
        s.ask("CONNECT 127.0.0.1:$port HTTP/1.1\r\n" + r.login("x") + "\r\n")
        r.drop()
        assertTrue(runCatching { s.getInputStream().read() }.getOrDefault(-1) == -1)
    }
}
