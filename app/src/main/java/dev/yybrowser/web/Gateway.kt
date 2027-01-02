package dev.yybrowser.web

import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ClientCertRequest
import android.webkit.HttpAuthHandler
import android.webkit.WebView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import dev.yybrowser.App
import dev.yybrowser.data.Names
import dev.yybrowser.data.SealedFile
import dev.yybrowser.data.Upstream
import dev.yybrowser.net.Authority
import dev.yybrowser.net.Client
import dev.yybrowser.net.Http
import dev.yybrowser.net.Relay
import java.io.File
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** プロキシ・DNS・リバースプロキシの設定を、WebView と、アプリ自身の通信（保存やリストの取得）に効かせる。 */
class Gateway(private val app: App) {
    val supported get() = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    /** つながらなかった理由を画面に出す */
    @Volatile
    var report: (String) -> Unit = {}
    private val reported = ConcurrentHashMap<String, Long>()

    private val network get() = app.store.settings.network
    private val secrets = SealedFile(File(app.filesDir, "proxies.bin"), "yybrowser.proxies", auth = false)
    private val authorityFile = SealedFile(File(app.filesDir, "authority.bin"), "yybrowser.authority", auth = false)
    private val passwords by lazy { ConcurrentHashMap(runCatching { secrets.read()?.let { Json.decodeFromString<Map<String, String>>(it) } }.getOrNull().orEmpty()) }

    private val relayed = lazy {
        Relay({ network }, ::password, ::authority, ::known, { text ->
            // 1 つのページから、同じ失敗がいくつも届く
            val now = System.currentTimeMillis()
            if (now - (reported.put(text, now) ?: 0) > 10_000) report(text)
        }, ::client)
    }
    private val relay by relayed

    /** アプリ自身の通信が、中継に名乗る名前 */
    private val asking = ThreadLocal<String>()

    fun start() {
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? =
                if (requestorType == RequestorType.PROXY && relayed.isInitialized() && requestingPrompt == relay.realm) {
                    PasswordAuthentication(asking.get().orEmpty(), relay.token.toCharArray())
                } else null
        })
        Http.open = ::open
        apply()
    }

    private fun open(u: URL, space: String, page: String?): HttpURLConnection {
        val host = u.host.lowercase()
        if (!network.covers(host)) return (u.openConnection() as HttpURLConnection).apply {
            if (network.client(host) != null) (this as? HttpsURLConnection)?.sslSocketFactory = relay.tlsFor(host).socketFactory
        }
        // 「:」は認証の名前に使えない（IPv6 のアドレス）
        asking.set("$space|" + Ads.hostOf(page.orEmpty()).lowercase().takeUnless { ':' in it }.orEmpty())
        return (u.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", relay.port))) as HttpURLConnection).apply {
            // 使い回すと、別のグループの道を通ることがある
            setRequestProperty("Connection", "close")
            (this as? HttpsURLConnection)?.sslSocketFactory = relay.tlsFor(host).socketFactory
        }
    }

    // ---- WebView ----

    private val main = Handler(Looper.getMainLooper())
    private var turn = 0
    private var ready = true
    private val waiting = mutableListOf<() -> Unit>()
    /** WebView に渡してあるもの。空の集まりは、何も渡していない */
    private var applied: Set<String>? = emptySet()

    /** 設定を WebView に渡す。UI のスレッドで呼ぶ。 */
    fun apply() {
        if (relayed.isInitialized()) Thread { relay.drop() }.start()
        if (!supported) return
        val hosts = network.relayed
        if (hosts == applied) return
        applied = hosts
        ready = false
        val mine = ++turn
        val done = Runnable { if (mine == turn) { ready = true; waiting.toList().also { waiting.clear() }.forEach { it() } } }
        val controller = ProxyController.getInstance()
        if (hosts?.isEmpty() == true) return controller.clearProxyOverride(main::post, done)
        // 中継につながらないときに直接つなぐことはしない（addDirect を足さない）
        val config = ProxyConfig.Builder().addProxyRule("127.0.0.1:${relay.port}")
        if (hosts != null && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)) {
            config.setReverseBypassEnabled(true)
            hosts.forEach(config::addBypassRule)
        }
        controller.setProxyOverride(config.build(), main::post, done)
    }

    fun whenReady(block: () -> Unit) {
        if (ready) block() else waiting += block
    }

    /** 中継からの認証の求めなら、どのグループのタブかを名乗る。ページには見せない。 */
    fun login(handler: HttpAuthHandler, host: String, realm: String?, space: Space): Boolean {
        if (!relayed.isInitialized() || realm != relay.realm || host.substringBefore(':') != "127.0.0.1") return false
        handler.proceed(space.key, relay.token)
        return true
    }

    /** [page] を見せているタブが、[url] を求める。要求が出る前に呼ぶ */
    fun expect(space: Space, page: String, url: String) {
        if (!network.proxied) return
        val p = Ads.hostOf(page).lowercase()
        val h = Ads.hostOf(url).lowercase()
        if (p.isNotEmpty() && h.isNotEmpty()) relay.expect(space.key, p, h)
    }

    fun show(space: Space, page: String) {
        if (network.proxied) Ads.hostOf(page).lowercase().ifEmpty { null }?.let { relay.show(space.key, it) }
    }

    /** リバースプロキシのページに差し込むスクリプトと、その出所。なければ null。[text] は `routes.js` */
    fun patch(text: String): Pair<String, Set<String>>? {
        val on = network.routes.filter { it.enabled && it.rewrite }
        if (on.isEmpty()) return null
        // ページを分ける転送は、直さないものも伝える。同じ名前のほかの転送に向けた URL を変えないため
        val data = buildJsonArray {
            for (r in network.routes.filter { it.enabled }) {
                val to = Names.authority(r.target.replaceFirst("*", "x")) ?: continue
                add(buildJsonObject {
                    put("host", r.host)
                    put("path", r.path)
                    put("base", if (r.rewrite) to.path else "")
                    put("to", if ('*' in r.target) to.origin.replaceFirst("//x", "//*") else to.origin)
                })
            }
        }
        return "($text)($data)" to on.flatMap { listOf("https://${it.host}", "http://${it.host}") }.toSet()
    }

    fun trusts(error: SslError): Boolean {
        if (error.primaryError != SslError.SSL_UNTRUSTED) return false
        val cert = error.certificate.x509Certificate ?: return false
        return known()?.vouches(cert, Ads.hostOf(error.url).lowercase()) == true
    }

    // ---- プロキシと転送のパスワード、転送に付けるヘッダー ----

    fun password(id: String) = passwords[id].orEmpty()

    fun setPassword(id: String, value: String) {
        if (value.isEmpty()) passwords.remove(id) else passwords[id] = value
        secrets.write(Json.encodeToString(passwords.toMap()))
    }

    /** 失敗したら例外 */
    fun test(u: Upstream, password: String) = relay.test(u, password, "duckduckgo.com")

    // ---- クライアント証明書 ----

    private val clients = ConcurrentHashMap<String, Client>()

    private fun client(host: String): Client? {
        val c = network.client(host) ?: return null
        return clients[c.id] ?: runCatching { Client.decode(password(c.id)) }.onFailure { Log.e("yybrowser", "クライアント証明書を読めません", it) }.getOrNull()?.also { clients[c.id] = it }
    }

    /** サーバーがクライアント証明書を求めた。プロキシを通っていても、ここに来る */
    fun identify(request: ClientCertRequest) {
        val host = request.host.orEmpty().lowercase()
        val c = client(host)
        if (c != null) return request.proceed(c.key, c.chain)
        // 証明書なしで続ける。要らないサイトもある
        request.cancel()
        report("$host がクライアント証明書を求めています。「プロキシと DNS」で登録できます")
    }

    /** WebView が覚えた「どの証明書を使うか」を忘れさせる。登録を変えたときに呼ぶ */
    fun forgetClients() {
        clients.clear()
        WebView.clearClientCertPreferences(null)
    }

    // ---- 証明局 ----

    private var ca: Authority? = null
    private var looked = false

    @Synchronized
    fun known(): Authority? {
        if (!looked) {
            looked = true
            ca = runCatching { authorityFile.read()?.let(Authority::decode) }.onFailure { Log.e("yybrowser", "証明局を読めません", it) }.getOrNull()
        }
        return ca
    }

    @Synchronized
    fun authority(): Authority = known() ?: create()

    /** 新しく作り直す。前のもので作った証明書は、信じなくなる。 */
    fun renew() {
        create()
        if (relayed.isInitialized()) relay.drop()
    }

    @Synchronized
    private fun create(): Authority = Authority.create().also {
        authorityFile.write(it.encode())
        ca = it
        looked = true
    }
}
