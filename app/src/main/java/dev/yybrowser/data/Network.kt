package dev.yybrowser.data

import java.net.IDN
import java.net.InetAddress
import java.net.URI
import kotlinx.serialization.Serializable

enum class ProxyKind(val label: String, val port: Int) {
    HTTP("HTTP", 8080),
    HTTPS("HTTPS（プロキシまで暗号化）", 443),
    SOCKS5("SOCKS5", 1080),
}

/** 経由するプロキシ。パスワードはここに入れず、[dev.yybrowser.web.Gateway] が暗号化して置く */
@Serializable
data class Upstream(val id: String, val name: String, val kind: ProxyKind, val host: String, val port: Int, val user: String = "")

/** ブラウザの中だけで効く名前。[name] は `*.example.home` の形でもよい */
@Serializable
data class DnsRecord(val name: String, val address: String)

/**
 * リバースプロキシの 1 件。[host] の [path] から下を [target] に渡す。[host] は `*.home.test` でもよく、
 * [target] の名前に `*` を書くと、当てはまった部分が入る。送るヘッダーとパスワードは [dev.yybrowser.web.Gateway] が暗号化して置く
 */
@Serializable
data class ReverseRoute(
    val id: String,
    val host: String,
    val path: String = "/",
    val target: String,
    /** 転送先に、元の名前を Host として渡す */
    val keepHost: Boolean = false,
    /** 転送先の証明書を確かめない */
    val insecure: Boolean = false,
    val enabled: Boolean = true,
    /** ページの中に書かれた URL を直す */
    val rewrite: Boolean = true,
    /** 転送先に送るユーザー名（空なら送らない） */
    val user: String = "",
    /** 答えに付けるヘッダー（1 行に 1 つ） */
    val reply: String = "",
) {
    val base get() = Names.authority(target)?.path.orEmpty()

    /** `*` に、開いた名前を当てはめる */
    fun at(name: String) = if (host.startsWith("*.")) copy(host = name, target = target.replaceFirst("*", name.removeSuffix(host.drop(1)))) else this

    /** 転送先の [at] が、この転送の中にあるか */
    fun covers(at: String): Boolean = base.trimEnd('/').let { at.startsWith(it) && (at.length == it.length || at[it.length] in "/?") }

    fun matches(at: String): Boolean {
        val p = path.trimEnd('/')
        return at.startsWith(p) && (at.length == p.length || at[p.length] in "/?")
    }

    /** ページが求めたパス（? から後も含む）を、転送先のパスにする。転送先にパスがなければ、そのまま渡す */
    fun outward(at: String): String {
        if (base.isEmpty()) return at
        val rest = at.removePrefix(path.trimEnd('/'))
        return base.trimEnd('/') + (if (rest.startsWith('/')) rest else (if (base.endsWith('/')) "/" else "") + rest)
    }

    /** 転送先が返したパス（転送や Cookie）を、ページから見たパスに戻す */
    fun inward(at: String): String {
        val b = base.trimEnd('/')
        if (base.isEmpty() || !covers(at)) return at
        // 転送先が自分の置き場所を知っていて、すでに正しいとき
        if (b.isEmpty() && path != "/" && matches(at)) return at
        return (path.trimEnd('/') + at.substring(b.length)).ifEmpty { "/" }
    }
}

/** [site]（サブドメインも含む）のサーバーが求めたときに送る、クライアント証明書。鍵は [dev.yybrowser.web.Gateway] が暗号化して置く */
@Serializable
data class ClientCert(val id: String, val site: String, val name: String, val expires: Long)

/** プロキシ・リバースプロキシ・DNS の設定。プロキシは id か [DIRECT] で指す。 */
@Serializable
data class Network(
    val proxies: List<Upstream> = emptyList(),
    /** ブラウザ全体 */
    val browser: String = DIRECT,
    /** タブのグループごと。なければブラウザ全体に従う */
    val spaces: Map<String, String> = emptyMap(),
    /** 表示しているページのドメインごと（サブドメインも含む）。何よりも優先する */
    val sites: Map<String, String> = emptyMap(),
    val dns: List<DnsRecord> = emptyList(),
    val routes: List<ReverseRoute> = emptyList(),
    val clients: List<ClientCert> = emptyList(),
) {
    /** どこかでプロキシを使う。サイト別でも、ページはどのドメインからでも読み込むので、どの通信先にも関わる */
    val proxied get() = browser != DIRECT || (spaces.values + sites.values).any { it != DIRECT }

    /** 中継を通すもの。null はすべて、空なら中継は要らない */
    val relayed: Set<String>? get() = if (proxied) null else (routes.filter { it.enabled }.map { it.host } + dns.map { it.name }).toSet()

    fun covers(host: String) = relayed?.any { Names.matches(host, it) } ?: true

    fun client(host: String): ClientCert? = clients.filter { Sites.within(host, it.site) }.maxByOrNull { it.site.length }

    /** ブラウザの中の DNS に登録した IP アドレス */
    fun address(host: String): String? =
        dns.filter { Names.matches(host, it.name) }.minWithOrNull(compareBy(Names.CLOSER) { it.name })?.address

    /** [host] に当てはまる転送。より細かい名前のものだけを使い、さらに細かい名前が DNS にあれば、そちらに譲る */
    private fun routes(host: String): List<ReverseRoute> {
        val all = routes.filter { it.enabled && Names.matches(host, it.host) }
        val best = all.map { it.host }.minWithOrNull(Names.CLOSER) ?: return emptyList()
        if (dns.any { Names.matches(host, it.name) && Names.CLOSER.compare(it.name, best) < 0 }) return emptyList()
        return all.filter { it.host == best }
    }

    fun hosts(host: String) = routes(host).isNotEmpty()

    fun route(host: String, path: String) = routes(host).filter { it.matches(path) }.maxByOrNull { it.path.trimEnd('/').length }?.at(host)

    private fun site(host: String) = sites.entries.filter { Sites.within(host, it.key) }.maxByOrNull { it.key.length }?.value

    /**
     * [page] を表示しているときに、[host] との通信に使うプロキシの id か [DIRECT]。ページの設定を、通信先のものより優先する。
     * [sure] でなければ、[page] は推し量ったもの（転送で移る先かもしれない）なので、通信先の設定を先にする。
     * 家の中の機器は、それ自身を指定したときだけプロキシを通す。
     */
    fun choose(space: String, host: String, page: String? = null, sure: Boolean = true): String {
        val own = site(host)
        if (Names.ip(address(host) ?: host)?.let(Names::local) == true) return own ?: DIRECT
        val shown = page?.let(::site)
        return (if (sure) shown ?: own else own ?: shown) ?: spaces[space] ?: browser
    }

    fun uses(id: String) = browser == id || id in spaces.values || id in sites.values

    companion object {
        const val DIRECT = "direct"
    }
}

object Names {
    /** 細かい名前が先。`*` のないもの、長いものの順 */
    val CLOSER: Comparator<String> = compareBy({ it.startsWith("*.") }, { -it.length })

    private val LABEL = Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")
    private val V4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    /** IP アドレスの表記なら、その値。名前を引くことはない */
    fun ip(text: String): InetAddress? {
        val t = text.removeSurrounding("[", "]")
        val v4 = V4.matchEntire(t)
        if (v4 != null) return if (v4.groupValues.drop(1).all { it.toInt() < 256 }) InetAddress.getByName(t) else null
        return if (':' in t && t.all { it in "0123456789abcdefABCDEF:." }) runCatching { InetAddress.getByName(t) }.getOrNull() else null
    }

    /** 家の中・端末の中・VPN の中のアドレスか */
    fun local(a: InetAddress): Boolean {
        val b = a.address.map { it.toInt() and 255 }
        return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress ||
            (b.size == 4 && b[0] == 100 && b[1] in 64..127) || (b.size == 16 && b[0] and 0xfe == 0xfc)
    }

    /** DNS やリバースプロキシに使う名前。使えなければ null。[wildcard] なら `*.` で始めてもよい */
    fun clean(input: String, wildcard: Boolean = false): String? {
        val t = input.trim().trimEnd('.')
        if (wildcard && t.startsWith("*.")) return tidy(t.drop(2), dotted = false)?.let { "*.$it" }
        return tidy(t, dotted = true)
    }

    private fun tidy(t: String, dotted: Boolean): String? {
        val name = runCatching { IDN.toASCII(t) }.getOrNull()?.lowercase() ?: return null
        val labels = name.split('.')
        return name.takeIf {
            name.length <= 253 && labels.all(LABEL::matches) && (labels.size > 1 || !dotted) &&
                // localhost は WebView が自分で開く。数字だけで終わるものは IP アドレスと紛れる
                labels.last() != "localhost" && !labels.last().all(Char::isDigit)
        }
    }

    fun matches(host: String, name: String) = if (name.startsWith("*.")) host.endsWith(name.drop(1)) else host == name

    class Authority(val https: Boolean, val host: String, val port: Int, val path: String) {
        /** Host に入れる形 */
        val name get() = (if (':' in host) "[$host]" else host) + if (port == (if (https) 443 else 80)) "" else ":$port"
        val origin get() = (if (https) "https://" else "http://") + name
    }

    /** `http://host:port/path`（http・https だけ）を読む */
    fun authority(url: String): Authority? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        val https = when (u.scheme?.lowercase()) { "https" -> true; "http" -> false; else -> return null }
        val host = u.host?.lowercase()?.removeSurrounding("[", "]")?.ifEmpty { null } ?: return null
        if (u.port > 65535 || u.port == 0) return null
        return Authority(https, host, if (u.port > 0) u.port else if (https) 443 else 80, u.rawPath.orEmpty())
    }

    /** 転送先の入力を整える。`192.168.1.10:3000` のように書いてもよい */
    fun target(input: String, wildcard: Boolean = false): String? {
        val t = input.trim().let { if ("://" in it) it else "http://$it" }
        // * は名前の中に 1 つだけ
        val a = authority(if (wildcard) t.replaceFirst("*", "x") else t) ?: return null
        return t.takeIf { '?' !in t && '#' !in t && '@' !in t && '*' !in a.host && '*' !in t.substringAfter("://").substringAfter('/', "") }
    }

    fun path(input: String): String? = ("/" + input.trim().trimStart('/')).takeIf { p -> p.all { it in '!'..'~' && it !in "?#" } }
}

/** 1 行に 1 つ、`名前: 値` の形で書いたヘッダー。値が空なら、そのヘッダーを消す */
object HeaderLines {
    private val NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")
    /** 通信の区切りに関わるもの。変えると壊れる */
    private val FIXED = setOf("host", "connection", "keep-alive", "content-length", "transfer-encoding", "upgrade", "te", "trailer", "expect", "proxy-authorization", "proxy-authenticate", "proxy-connection")

    /** 使えない行があれば null */
    fun parse(text: String): List<Pair<String, String>>? = text.lines().filter { it.isNotBlank() }.map { l ->
        val (n, v) = l.split(':', limit = 2).takeIf { it.size == 2 }?.map { it.trim() } ?: return null
        if (!NAME.matches(n) || n.lowercase() in FIXED || v.any { it !in ' '..'~' }) return null
        n to v
    }
}
