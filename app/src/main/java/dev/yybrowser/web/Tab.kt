package dev.yybrowser.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.View
import android.view.ViewStructure
import android.view.autofill.AutofillManager
import android.webkit.ClientCertRequest
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.Profile
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.yybrowser.core.Native
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** 1 つのタブ。プロファイル（Cookie などの置き場所）は作るときに決まり、変わらない。 */
@SuppressLint("SetJavaScriptEnabled")
class Tab(private val browser: Browser, val space: Space, private val profile: Profile, private val opener: String? = null, private val source: String? = opener) {
    var title by mutableStateOf("")
        private set
    /** 開いているページ。空なら新しいタブの画面 */
    var url by mutableStateOf("")
        private set
    var progress by mutableIntStateOf(100)
        private set
    var blocked by mutableIntStateOf(0)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var canGoForward by mutableStateOf(false)
        private set
    var hasLogin by mutableStateOf(false)
        private set
    /** 新しいパスワードを決める欄がある（新規登録・パスワードの変更） */
    var asksNewPassword by mutableStateOf(false)
        private set
    var desktop by mutableStateOf(false)
        private set
    var crashed by mutableStateOf(false)
        private set

    /** ページに渡したファイルの写し。タブを閉じると消す */
    val uploads = Uploads.folder(browser.activity)

    val cookies: CookieManager get() = profile.cookieManager

    /** 別のスレッド（要求の照合）から読むページの URL */
    @Volatile
    private var page = ""
    private val counter = AtomicInteger()
    private val frames = mutableListOf<Pair<String, JavaScriptReplyProxy>>()

    val web: WebView = PageView(browser.activity) { browser.store.settings.systemAutofill }.apply {
        // プロファイルは、ほかの何よりも先に決める
        WebViewCompat.setProfile(this, profile.name)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            setGeolocationEnabled(false)
        }
        cookies.setAcceptThirdPartyCookies(this, false)
        isSaveEnabled = false
        webViewClient = Client()
        webChromeClient = Chrome()
        setDownloadListener { url, _, disposition, type, _ ->
            // ダウンロードになった URL へは移っていない
            page = this.url.orEmpty()
            browser.askDownload(this@Tab, url, disposition, type)
        }
        setOnLongClickListener { longPress() }
        WebViewCompat.addWebMessageListener(this, "yyb", setOf("*")) { _, message, origin, isMain, reply ->
            message.data?.let { onMessage(it, origin, isMain, reply) }
        }
        WebViewCompat.addDocumentStartJavaScript(this, browser.pageScript, setOf("*"))
    }

    private var noRtc: ScriptHandler? = null
    private var routes: ScriptHandler? = null
    private var patch: Pair<String, Set<String>>? = null

    init {
        applySound()
        applyProxy()
        applyUserAgent()
    }

    /** プロキシとリバースプロキシのためのスクリプトを、設定に合わせて差し込む。WebRTC はプロキシを通らず、元の IP アドレスを相手に伝えるので、プロキシを使う間は使わせない。 */
    fun applyProxy() {
        val on = browser.store.settings.network.proxied
        if (on && noRtc == null) noRtc = WebViewCompat.addDocumentStartJavaScript(
            web, "for(const k of['RTCPeerConnection','webkitRTCPeerConnection'])try{delete window[k]}catch{}", setOf("*"),
        ) else if (!on) { noRtc?.remove(); noRtc = null }
        // ページの CSP に止められないよう、転送するときではなく、ここで差し込む
        val next = browser.app.gateway.patch(browser.routeScript)
        if (next == patch) return
        routes?.remove()
        routes = next?.let { (script, origins) -> WebViewCompat.addDocumentStartJavaScript(web, script, origins) }
        patch = next
    }

    fun applySound() = WebViewCompat.setAudioMuted(web, !browser.store.settings.sound)

    private fun applyUserAgent() {
        web.settings.userAgentString = UserAgent.string(browser.chromeVersion, desktop)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            val v = browser.chromeVersion
            val brands = listOf("Chromium" to v, "Not=A?Brand" to "24").map { (b, n) ->
                UserAgentMetadata.BrandVersion.Builder().setBrand(b).setMajorVersion(n).setFullVersion("$n.0.0.0").build()
            }
            WebSettingsCompat.setUserAgentMetadata(
                web.settings,
                UserAgentMetadata.Builder().setBrandVersionList(brands).setFullVersion("$v.0.0.0")
                    .setPlatform(if (desktop) "Linux" else "Android").setPlatformVersion("").setModel("").setMobile(!desktop).build(),
            )
        }
    }

    fun switchDesktop() {
        desktop = !desktop
        applyUserAgent()
        web.reload()
    }

    /** キャッシュを使わない読み込みの進み具合 */
    private enum class Fresh { NO, ASKED, LOADING }
    private var fresh = Fresh.NO

    /** ページも画像などの部品も、すべてサイトから取り直す。ログインの状態は変えない。 */
    fun reloadFresh() {
        browser.scope.launch {
            // Service Worker が前に取ったものを返すことがあるので、登録を外す（ページが必要なら登録し直す）
            web.evaluateJavascript(
                "(async()=>{try{await(await navigator.serviceWorker.getRegistration())?.unregister()}catch{}self.yybFresh=1})()", null,
            )
            withTimeoutOrNull(1000) { while (eval("String(self.yybFresh)") != "1") delay(30) }
            if (this@Tab !in browser.tabs) return@launch
            fresh = Fresh.ASKED
            web.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            // メモリーに残っている部品は、上の設定に関わらず使われる
            web.clearCache(false)
            web.reload()
        }
    }

    fun load(target: String) {
        url = target
        crashed = false
        // 中継の用意ができる前に読むと、プロキシを通らずに出てしまう
        browser.app.gateway.whenReady { if (!gone) web.loadUrl(target) }
    }

    /** [src] を見つけたページ。画像だけを開いたタブや、ダウンロードのために開いた空のタブなら、開いた元のページ */
    fun pageOf(src: String): String = if (source != null && (url.isEmpty() || url == src)) source else url

    /** 戻る先がなければ false */
    fun back(): Boolean = web.canGoBack().also { if (it) web.goBack() }

    private var gone = false

    fun destroy() {
        gone = true
        uploads.deleteRecursively()
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        web.stopLoading()
        web.clearCache(true)
        web.destroy()
    }

    private fun refresh() {
        val u = web.url.orEmpty()
        if (u.isNotEmpty()) url = u
        canGoBack = web.canGoBack()
        canGoForward = web.canGoForward()
    }

    // ---- ページとのやり取り ----

    private fun onMessage(text: String, origin: Uri, isMain: Boolean, reply: JavaScriptReplyProxy) {
        val kind = text.substringBefore('\n')
        val body = text.substringAfter('\n', "")
        if (kind == "hello") {
            // ページが変わったら、前のページのフレームを忘れる
            if (isMain) frames.clear()
            frames += (Address.origin(origin.toString()) ?: "null") to reply
        }
        when (kind) {
            "blob" -> browser.onBlob(body, reply)
            "hello", "tokens" -> {
                val top = page
                if (!browser.ads.activeOn(top)) return
                val frame = if (isMain) top else "$origin/"
                browser.scope.launch {
                    val css = withContext(Dispatchers.Default) {
                        runCatching { if (kind == "hello") Native.hostCss(frame) else Native.genericCss(frame, body) }.getOrDefault("")
                    }
                    if (css.isNotEmpty()) runCatching { reply.postMessage(css) }
                }
            }
            "form" -> if (isMain) hasLogin = true
            "newpass" -> if (isMain) asksNewPassword = true
            "login" -> if (isMain) {
                val o = Address.origin(origin.toString()) ?: return
                val v = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return
                fun str(k: String) = (v[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty().take(1000)
                if (str("password").isNotEmpty()) browser.offerSave(this, o, str("user"), str("password"))
            }
        }
    }

    /** [origin] のフレームとやり取りする口 */
    fun framesOf(origin: String) = frames.filter { it.first == origin }.map { it.second }

    private suspend fun eval(script: String): String {
        val d = CompletableDeferred<String>()
        web.evaluateJavascript(script) { d.complete(it) }
        return (runCatching { Json.parseToJsonElement(d.await()) }.getOrNull() as? JsonPrimitive)?.content.orEmpty()
    }

    /** ログインの欄に入れる。出所が今のページと同じときだけ（開いている間にページが変わることがある）。 */
    fun fill(origin: String, user: String, password: String): Boolean {
        if (Address.origin(web.url.orEmpty()) != origin) return false
        web.evaluateJavascript(
            """((user,pass,origin)=>{
            if(location.origin!==origin)return;
            const shown=e=>e.getClientRects().length>0&&!e.disabled&&!e.readOnly;
            const set=(e,v)=>{Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,v);
              for(const t of['input','change'])e.dispatchEvent(new Event(t,{bubbles:true}))};
            const all=[...document.querySelectorAll('input')].filter(shown);
            const p=all.findIndex(e=>e.type==='password');
            const names=(p<0?all:all.slice(0,p).reverse());
            const u=names.find(e=>['text','email','tel'].includes(e.type));
            if(u&&user)set(u,user);
            if(p>=0)set(all[p],pass);
            })(${JsonPrimitive(user)},${JsonPrimitive(password)},${JsonPrimitive(origin)})""", null,
        )
        return true
    }

    /** パスワードの欄の前にある、名前の欄の中身 */
    suspend fun loginName(): String = eval(
        """(()=>{const all=[...document.querySelectorAll('input')];
        const u=all.slice(0,all.findIndex(e=>e.type==='password')+1).reverse().find(e=>['text','email','tel'].includes(e.type)&&e.value);
        return u?u.value:''})()""",
    ).take(1000)

    /** 新しいパスワードの欄（確認の欄も）に入れる。今のパスワードの欄には入れない。入れられなければ false */
    suspend fun fillNew(origin: String, password: String): Boolean {
        if (Address.origin(web.url.orEmpty()) != origin) return false
        return eval(
            """((pass,origin)=>{
            if(location.origin!==origin)return'';
            const has=(e,n)=>(e.getAttribute('autocomplete')||'').toLowerCase().includes(n);
            const all=[...document.querySelectorAll('input[type=password]')].filter(e=>e.getClientRects().length>0&&!e.disabled&&!e.readOnly);
            let to=all.filter(e=>has(e,'new-password'));
            if(!to.length){to=all.filter(e=>!has(e,'current-password'));if(to.length>2)to=to.slice(1)}
            for(const e of to){Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,pass);
              for(const t of['input','change'])e.dispatchEvent(new Event(t,{bubbles:true}))}
            return to.length?'1':'';
            })(${JsonPrimitive(password)},${JsonPrimitive(origin)})""",
        ) == "1"
    }

    private fun longPress(): Boolean {
        val hit = web.hitTestResult
        return when (hit.type) {
            WebView.HitTestResult.IMAGE_TYPE -> browser.showContext(this, image = hit.extra, link = null)
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> browser.showContext(this, image = null, link = hit.extra)
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                // 画像の URL は hit に、リンクの URL は別に聞かないと分からない
                val handler = android.os.Handler(android.os.Looper.getMainLooper()) { m ->
                    browser.showContext(this, image = hit.extra, link = m.data.getString("url"))
                }
                web.requestFocusNodeHref(handler.obtainMessage())
                true
            }
            else -> false
        }
    }

    // ---- 要求 ----

    private fun check(request: WebResourceRequest): WebResourceResponse? {
        val u = request.url.toString()
        if (request.isForMainFrame) {
            // 開いたとたんに広告へ飛ぶポップアップだけは、ページごと止める
            if (opener != null && page.isEmpty() && browser.ads.blocks(u, opener, "sub_frame|other")) {
                browser.scope.launch { browser.close(this@Tab); browser.notice("広告のポップアップを止めました") }
                return blockedResponse()
            }
            page = u
            // 続く要求より先に、ここで数え直す（onPageStarted は遅れて届くことがある）
            counter.set(0)
            browser.app.gateway.expect(space, u, u)
            web.post { if (browser.current === this) browser.app.gateway.show(space, u) }
            web.post { blocked = counter.get() }
            return null
        }
        if (!browser.ads.blocks(u, page, Ads.kinds(u, request.requestHeaders))) {
            browser.app.gateway.expect(space, page, u)
            return null
        }
        counter.incrementAndGet()
        web.post { blocked = counter.get() }
        return blockedResponse()
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = check(request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            when (request.url.scheme?.lowercase()) {
                "http", "https", "about", "data", "blob", "javascript" -> return false
            }
            if (request.isForMainFrame && request.hasGesture()) browser.askExternal(request.url.toString())
            return true
        }

        override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
            page = u
            if (browser.current === this@Tab) browser.app.gateway.show(space, u)
            if (fresh == Fresh.ASKED) fresh = Fresh.LOADING
            hasLogin = false
            asksNewPassword = false
            crashed = false
            url = u
            title = ""
            refresh()
        }

        override fun onPageFinished(view: WebView, u: String) {
            if (fresh == Fresh.LOADING) {
                fresh = Fresh.NO
                view.settings.cacheMode = WebSettings.LOAD_DEFAULT
            }
            refresh()
        }

        override fun doUpdateVisitedHistory(view: WebView, u: String, isReload: Boolean) = refresh()

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            // 自分の証明局が、このサイトのために作ったもの
            if (browser.app.gateway.trusts(error)) return handler.proceed()
            handler.cancel()
            browser.notice("証明書に問題があるため、接続を止めました: ${Ads.hostOf(error.url)}")
        }

        override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String?) {
            if (!browser.app.gateway.login(handler, host, realm, space)) browser.askHttpAuth(this@Tab, handler, host, realm.orEmpty())
        }

        override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) = browser.app.gateway.identify(request)

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            crashed = true
            browser.replaceCrashed(this@Tab)
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, p: Int) { progress = p }
        override fun onReceivedTitle(view: WebView, t: String?) { title = t.orEmpty() }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            if (!isUserGesture) return false
            val tab = browser.newTab(space, opener = page)
            (result.obj as WebView.WebViewTransport).webView = tab.web
            result.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) { if (opener != null) browser.close(this@Tab) }
        override fun onShowCustomView(view: View, callback: CustomViewCallback) = browser.enterFullscreen(view, callback)
        override fun onHideCustomView() = browser.leaveFullscreen()

        // ロックの画面の上に、ページのダイアログを出させない
        private fun refuse(result: JsResult) = browser.covered.also { if (it) result.cancel() }
        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult) = refuse(result)
        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult) = refuse(result)
        override fun onJsPrompt(view: WebView, url: String?, message: String?, value: String?, result: JsPromptResult) = refuse(result)
        override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult) = refuse(result)

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean =
            browser.chooseFile(this@Tab, callback, params)

        // カメラ・マイク・位置情報は使わせない
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)
    }

    companion object {
        fun blockedResponse() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked by yybrowser", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /** Service Worker の要求にも広告ブロックを効かせる。どのページのものかは Referer から推し量る。 */
        fun serviceWorker(ads: Ads, gateway: Gateway, space: Space) = object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                val u = request.url.toString()
                val from = request.requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: return null
                if (ads.blocks(u, from, Ads.kinds(u, request.requestHeaders))) return blockedResponse()
                gateway.expect(space, from, u)
                return null
            }
        }
    }
}

object UserAgent {
    /** Chrome と同じ、端末の機種を含まない形。 */
    fun string(version: String, desktop: Boolean): String {
        val (os, mobile) = if (desktop) "X11; Linux x86_64" to "" else "Linux; Android 10; K" to " Mobile"
        return "Mozilla/5.0 ($os) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version.0.0.0$mobile Safari/537.36"
    }
}

/**
 * [autofill] が切なら、ページの欄もサイトの名前も端末の自動入力サービスに渡さない WebView。
 * importantForAutofill は、新しい Android では無視されることがあるので使わない。
 */
@SuppressLint("ViewConstructor")
private class PageView(context: Context, private val autofill: () -> Boolean) : WebView(
    object : ContextWrapper(context) {
        // Context.AUTOFILL_MANAGER_SERVICE は公開されていないので、クラスから名前を引く
        private val service = getSystemServiceName(AutofillManager::class.java)

        override fun getSystemService(name: String): Any? = if (name == service && !autofill()) null else super.getSystemService(name)
    },
) {
    // 開いたままのタブは、作ったときの窓口を持ち続けている
    override fun onProvideAutofillVirtualStructure(structure: ViewStructure, flags: Int) {
        if (autofill()) super.onProvideAutofillVirtualStructure(structure, flags)
    }
}
