package dev.yybrowser.web

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import dev.yybrowser.App
import dev.yybrowser.data.Network
import dev.yybrowser.data.PrivateKeep
import dev.yybrowser.data.SessionGroup
import dev.yybrowser.data.Store
import dev.yybrowser.data.VaultIndex
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 画面に出す問い合わせ */
sealed interface Ask {
    class Context(val tab: Tab, val image: String?, val link: String?) : Ask
    class Download(val tab: Tab, val url: String, val name: String, val type: String?) : Ask
    /** [url] を、[from] とは別のログインの状態で開く */
    class OpenIn(val url: String, val from: Space) : Ask
    class External(val url: String) : Ask
    class HttpAuth(val tab: Tab, val handler: HttpAuthHandler, val host: String, val realm: String) : Ask
}

class LoginOffer(val origin: String, val user: String, val password: String)

/** タブの集まりと、ページからの問い合わせ。画面と同じ寿命。 */
class Browser(val activity: Activity, val app: App, val scope: CoroutineScope) {
    val store = app.store
    val ads = app.ads
    val chromeVersion = app.chromeVersion
    val routeScript = activity.assets.open("routes.js").bufferedReader().use { r -> r.readText().let { it.substring(it.indexOf("(R) =>")) } }
    val pageScript = activity.assets.open("page.js").bufferedReader().use { it.readText() }

    val tabs = mutableStateListOf<Tab>()
    var current by mutableStateOf<Tab?>(null)
        private set
    var ask by mutableStateOf<Ask?>(null)
    var loginOffer by mutableStateOf<LoginOffer?>(null)

    /** アプリのロックで覆われているか。覆われている間はページを休ませる */
    var covered by mutableStateOf(false)
        private set
    var vaultIndex by mutableStateOf(VaultIndex())
        private set
    var fullscreen by mutableStateOf<View?>(null)
        private set
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    val notices = Channel<String>(Channel.UNLIMITED)

    /** ファイルを選ぶ画面を開く（Activity が入れる）。開けなければ false。何も選ばれなければ空で呼ぶ */
    var pickFiles: (Intent, (List<Uri>) -> Unit) -> Boolean = { _, _ -> false }

    /** その置き場所のデータを消したとき */
    var onWiped: (Space) -> Unit = {}

    /** 保存した情報で入れたもの。同じものを「保存しますか」と聞かない */
    private var filled: LoginOffer? = null
    private var privateProfile: Profile? = null
    /** ログインを残すプロファイルのうち、使ったものの Cookie */
    private val kept = mutableSetOf<CookieManager>()

    init {
        ProfileStore.getInstance().run {
            watch(getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME), Space.Normal)
        }
        refreshVault()
        app.gateway.report = { text -> scope.launch { notice(text) } }
    }

    fun notice(text: String) {
        notices.trySend(text)
    }

    fun refreshVault() {
        scope.launch { vaultIndex = withContext(Dispatchers.IO) { app.vault.index } }
    }

    // ---- タブ ----

    private fun watch(p: Profile, space: Space) = p.serviceWorkerController.setServiceWorkerClient(Tab.serviceWorker(ads, app.gateway, space))

    private fun profileOf(space: Space): Profile = ProfileStore.getInstance().run {
        when (space) {
            Space.Normal -> getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME)
            is Space.Group -> getOrCreateProfile(GROUP_PREFIX + space.id).also { watch(it, space) }
            Space.Private -> privateProfile ?: openPrivate()
        }
    }.also { if (space != Space.Private) kept += it.cookieManager }

    /** 残しているものがあれば続きを使い、なければ新しく作る */
    private fun openPrivate(): Profile {
        val name = store.settings.privateProfile.ifEmpty { PRIVATE_PREFIX + UUID.randomUUID() }
        return ProfileStore.getInstance().getOrCreateProfile(name).also {
            privateProfile = it
            watch(it, Space.Private)
            usePrivate()
        }
    }

    /** 今使っているプライベートのデータを、設定した期間だけ残すように書いておく */
    private fun usePrivate() {
        val p = privateProfile ?: return
        if (store.settings.privateKeep == PrivateKeep.NONE) return
        store.update { it.copy(privateProfile = p.name, privateUsedAt = System.currentTimeMillis()) }
    }

    private val privateOpen get() = tabs.any { it.space == Space.Private }

    fun keepPrivate(keep: PrivateKeep) {
        store.update { it.copy(privateKeep = keep) }
        when {
            keep != PrivateKeep.NONE -> if (privateOpen) usePrivate()
            // 開いているタブのものは、閉じたときに消す。途中で止められても、次の起動で消える
            privateOpen -> store.update { it.copy(privateProfile = "") }
            else -> wipePrivate()
        }
    }

    val defaultSpace get() = if (store.settings.privateByDefault) Space.Private else Space.Normal

    /** [tab] から「新しいタブ」を開くときの置き場所。グループの中なら、同じグループ */
    fun beside(tab: Tab): Space = tab.space as? Space.Group ?: defaultSpace

    fun label(space: Space): String = when (space) {
        Space.Private -> "プライベート"
        Space.Normal -> "通常"
        is Space.Group -> store.settings.groups.firstOrNull { it.id == space.id }?.name.orEmpty()
    }

    fun newTab(space: Space = defaultSpace, url: String? = null, opener: String? = null, source: String? = opener): Tab {
        // 起動したまま、残す期間が過ぎていることがある
        if (space == Space.Private && !privateOpen && !store.settings.run { privateKeep.holds(privateUsedAt) }) wipePrivate()
        val tab = Tab(this, space, profileOf(space), opener, source)
        val at = tabs.indexOf(current)
        tabs.add(if (at < 0) tabs.size else at + 1, tab)
        select(tab)
        url?.let { tab.load(it) }
        return tab
    }

    fun select(tab: Tab) {
        current?.takeIf { it !== tab }?.web?.onPause()
        if (!covered) tab.web.onResume() else tab.web.onPause()
        current = tab
        app.gateway.show(tab.space, tab.url)
        loginOffer = null
    }

    fun close(tab: Tab) {
        val at = tabs.indexOf(tab)
        if (at < 0) return
        dismissFor(tab)
        tabs.removeAt(at)
        if (current === tab) {
            current = null
            tabs.getOrNull(at.coerceAtMost(tabs.size - 1))?.let(::select)
        }
        tab.destroy()
        if (tab.space == Space.Private && !privateOpen) leavePrivate()
        if (tabs.isEmpty()) newTab()
    }

    private fun dismissFor(tab: Tab) {
        when (val a = ask) {
            is Ask.HttpAuth -> if (a.tab === tab) { a.handler.cancel(); ask = null }
            is Ask.Context -> if (a.tab === tab) ask = null
            is Ask.Download -> if (a.tab === tab) ask = null
            else -> {}
        }
        if (current === tab) { loginOffer = null; leaveFullscreen() }
    }

    private fun closeAll(space: Space) {
        val gone = tabs.filter { it.space == space }
        gone.forEach(::dismissFor)
        tabs.removeAll(gone)
        if (current in gone) {
            current = null
            tabs.lastOrNull()?.let(::select)
        }
        gone.forEach { it.destroy() }
    }

    /** プライベートのタブをすべて閉じ、Cookie・保存データ・キャッシュを消す。 */
    fun endPrivate() {
        closeAll(Space.Private)
        wipePrivate()
        if (tabs.isEmpty()) newTab()
    }

    /** プライベートのタブがなくなった。残す設定なら、ログインの状態だけを残す */
    private fun leavePrivate() {
        if (store.settings.privateKeep == PrivateKeep.NONE) return wipePrivate()
        filled = null
        usePrivate()
        flushPrivate()
        onWiped(Space.Private)
    }

    private fun flushPrivate() {
        val cookies = privateProfile?.cookieManager ?: return
        thread { cookies.flush() }
    }

    private fun wipePrivate() {
        // 起動してからまだ開いていない、前回までのものも消す
        val p = privateProfile ?: store.settings.privateProfile.takeIf { it.isNotEmpty() }?.let { ProfileStore.getInstance().getOrCreateProfile(it) } ?: return
        // 使ったプロファイルは起動中には消せないので、今は中身を空にし、入れ物は次の起動で消す
        privateProfile = null
        store.update { it.copy(privateProfile = "") }
        filled = null
        wipe(p)
        onWiped(Space.Private)
    }

    // ---- セッショングループ ----

    fun addGroup(name: String): Space.Group {
        val g = SessionGroup(UUID.randomUUID().toString(), name)
        store.update { it.copy(groups = it.groups + g) }
        return Space.Group(g.id)
    }

    fun renameGroup(id: String, name: String) =
        store.update { s -> s.copy(groups = s.groups.map { if (it.id == id) it.copy(name = name) else it }) }

    /** グループのタブをすべて閉じ、ログインの状態と保存データを消す。 */
    fun clearGroup(id: String) {
        val space = Space.Group(id)
        closeAll(space)
        wipe(profileOf(space))
        onWiped(space)
        if (tabs.isEmpty()) newTab()
    }

    fun removeGroup(id: String) {
        // 途中でアプリが終わっても、次の起動で残りを消せるよう、先に書く
        store.update { s -> s.copy(groups = s.groups.filterNot { it.id == id }, goneGroups = s.goneGroups + id) }
        changeNetwork { it.copy(spaces = it.spaces - Space.Group(id).key) }
        clearGroup(id)
    }

    /** ログインの直後にアプリが止められても残るよう、Cookie を書き出す。 */
    fun keepLogins() {
        if (privateOpen && store.settings.privateKeep != PrivateKeep.NONE) {
            usePrivate()
            flushPrivate()
        }
        val all = kept.toList()
        thread { all.forEach { it.flush() } }
    }

    /** 通常のタブが残した Cookie などを消す。 */
    fun wipeNormal() = wipe(ProfileStore.getInstance().getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME))

    private fun wipe(p: Profile) {
        p.cookieManager.removeAllCookies(null)
        p.cookieManager.flush()
        p.geolocationPermissions.clearAll()
        val storage: WebStorage = p.webStorage
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            WebStorageCompat.deleteBrowsingData(storage) {}
        } else {
            storage.deleteAllData()
        }
    }

    fun destroy() {
        leaveFullscreen()
        (ask as? Ask.HttpAuth)?.handler?.cancel()
        val used = privateOpen
        tabs.forEach { it.destroy() }
        tabs.clear()
        if (used) leavePrivate()
    }

    /** 描画のプロセスが落ちた WebView は使えないので、同じページのタブに置き換える。 */
    fun replaceCrashed(tab: Tab) {
        val at = tabs.indexOf(tab)
        if (at < 0) return
        dismissFor(tab)
        val fresh = Tab(this, tab.space, profileOf(tab.space))
        tabs[at] = fresh
        val shown = current === tab
        if (shown) current = null
        tab.destroy()
        if (shown) select(fresh)
        // 落ちるページを読み直し続けないよう、開き直すのは利用者に任せる
        notice("ページが落ちました。もう一度開いてください: ${tab.url}")
    }

    /** プロキシ・DNS・リバースプロキシの設定を変える */
    fun changeNetwork(change: (Network) -> Network) {
        store.update { it.copy(network = change(it.network)) }
        app.gateway.apply()
        tabs.forEach { it.applyProxy() }
    }

    fun applySound() = tabs.forEach { it.applySound() }

    // ---- ページからの問い合わせ ----

    fun showContext(tab: Tab, image: String?, link: String?): Boolean {
        if (image == null && link == null) return false
        ask = Ask.Context(tab, image, link)
        return true
    }

    fun askDownload(tab: Tab, url: String, disposition: String?, type: String?) {
        // 種類が「不明」なら伝えない。伝えると、a.zip も a.bin にされる
        val known = type?.takeUnless { it.substringBefore(';').trim().lowercase().endsWith("octet-stream") }
        val name = android.webkit.URLUtil.guessFileName(url.takeIf { it.startsWith("http") }, disposition, known)
        // 保存先を選んでいる間に、ページが捨てないようにする
        if (url.startsWith("blob:")) holders(tab, url).forEach { runCatching { it.postMessage(request(url)) } }
        ask = Ask.Download(tab, url, name, type)
    }

    fun askExternal(url: String) {
        ask = Ask.External(url)
    }

    fun cover(on: Boolean) {
        covered = on
        current?.web?.run { if (on) onPause() else onResume() }
    }

    fun askHttpAuth(tab: Tab, handler: HttpAuthHandler, host: String, realm: String) {
        (ask as? Ask.HttpAuth)?.handler?.cancel()
        ask = Ask.HttpAuth(tab, handler, host, realm)
    }

    fun offerSave(tab: Tab, origin: String, user: String, password: String) {
        if (tab !== current || origin in vaultIndex.never) return
        // 名前を知らずに保存したものは、名前が分かったら聞く
        filled?.let { if (it.origin == origin && it.password == password && (it.user.isNotEmpty() || user.isEmpty())) return }
        loginOffer = LoginOffer(origin, user, password)
    }

    fun rememberFilled(origin: String, user: String, password: String) {
        filled = LoginOffer(origin, user, password)
    }

    /** ほかのアプリで開く。ページが、アプリの中の公開していない画面などを指せないようにする。 */
    fun openExternal(url: String) {
        val intent = try {
            if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url))
        } catch (e: java.net.URISyntaxException) {
            return notice("リンクの書き方が正しくありません")
        }
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            val fallback = intent.getStringExtra("browser_fallback_url")
            if (fallback != null && Address.origin(fallback) != null) current?.load(fallback) else notice("開けるアプリがありません")
        }
    }

    /** blob: の一部。大きさが負なら、そのフレームにはない */
    private class Piece(val size: Long, val data: String, val from: JavaScriptReplyProxy)
    private val pieces = mutableMapOf<String, Channel<Piece>>()

    fun onBlob(body: String, from: JavaScriptReplyProxy) {
        val (id, size, data) = body.split('\n', limit = 3).takeIf { it.size == 3 } ?: return
        pieces[id]?.trySend(Piece(size.toLongOrNull() ?: -1, data, from))
    }

    /** [url] の blob: を持っているかもしれないフレーム。ボタンが別のタブを開いたときは、元のタブにある */
    private fun holders(tab: Tab, url: String): List<JavaScriptReplyProxy> {
        val origin = Address.origin(url.removePrefix("blob:")) ?: return tab.framesOf("null")
        return tabs.filter { it.space == tab.space }.flatMap { it.framesOf(origin) }
    }

    private fun request(url: String, id: String? = null, at: Long = 0) = "\u0001" + buildJsonObject {
        put("url", url)
        if (id != null) { put("id", id); put("at", at); put("len", PIECE) }
    }

    /** data: と blob: の中身を [out] に書く。大きくてもよいよう、少しずつ受け取る。 */
    suspend fun readLocal(tab: Tab, url: String, out: File, progress: (at: Long, size: Long) -> Unit) {
        if (url.startsWith("data:")) {
            val (head, body) = url.removePrefix("data:").split(',', limit = 2).takeIf { it.size == 2 } ?: throw IOException("データの形式が違います")
            return withContext(Dispatchers.IO) {
                val text = Uri.decode(body)
                out.writeBytes(if (head.endsWith(";base64")) Base64.decode(text, Base64.DEFAULT) else text.toByteArray())
            }
        }
        if (!url.startsWith("blob:")) throw IOException("この形式の URL は保存できません")
        val id = UUID.randomUUID().toString()
        val channel = Channel<Piece>(Channel.UNLIMITED)
        pieces[id] = channel
        try {
            val frames = holders(tab, url)
            frames.forEach { runCatching { it.postMessage(request(url, id)) } }
            var missing = 0
            var piece: Piece? = null
            while (piece == null && missing < frames.size) {
                val p = withTimeoutOrNull(60_000) { channel.receive() } ?: break
                if (p.size >= 0) piece = p else missing++
            }
            var now = piece ?: throw IOException(UNREADABLE)
            val (size, from) = now.size to now.from
            var at = 0L
            withContext(Dispatchers.IO) { out.outputStream() }.use { stream ->
                while (true) {
                    val bytes = withContext(Dispatchers.IO) { Base64.decode(now.data, Base64.DEFAULT).also { stream.write(it) } }
                    if (now.size != size || bytes.size.toLong() != minOf(PIECE, size - at)) throw IOException(UNREADABLE)
                    at += bytes.size
                    progress(at, size)
                    if (at >= size) break
                    from.postMessage(request(url, id, at))
                    // 最初の問い合わせに遅れて答えた、ほかのフレームのものは捨てる
                    now = withTimeoutOrNull(60_000) { var p = channel.receive(); while (p.from !== from && p.size < 0) p = channel.receive(); p } ?: throw IOException(UNREADABLE)
                }
            }
        } finally {
            pieces.remove(id)
        }
    }

    // ---- 全画面の動画・ファイルの選択 ----

    fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreen != null) return callback.onCustomViewHidden()
        fullscreen = view
        fullscreenCallback = callback
    }

    fun leaveFullscreen() {
        val c = fullscreenCallback ?: return
        fullscreen = null
        fullscreenCallback = null
        c.onCustomViewHidden()
    }

    fun chooseFile(tab: Tab, callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        return pickFiles(Uploads.intent(params)) { picked ->
            // ページには必ず 1 度だけ答える（答えないと、その欄が二度と反応しなくなる）
            if (picked.isEmpty()) callback.onReceiveValue(null)
            else deliver(tab, callback) { picked.map { Uploads.prepare(activity, it, tab.uploads) } }
        }
    }

    private fun deliver(tab: Tab, callback: ValueCallback<Array<Uri>>, prepare: () -> List<Uri>) {
        scope.launch {
            val slow = launch {
                delay(1500)
                notice("選んだファイルを読み込んでいます…")
            }
            val ready = runCatching { withContext(Dispatchers.IO) { prepare() } }
            slow.cancel()
            ready.onFailure { notice("選んだファイルを読めません: ${it.message}") }
            // 読んでいる間にタブを閉じていれば、写しを残さない
            if (tab in tabs) callback.onReceiveValue(ready.getOrNull()?.toTypedArray()) else tab.uploads.deleteRecursively()
        }
    }

    companion object {
        /** 一度に受け取る大きさ */
        private const val PIECE = 2L * 1024 * 1024
        private const val UNREADABLE = "ページの中のデータを読めません。ページを開いたまま、もう一度ボタンを押してください"

        const val PRIVATE_PREFIX = "private-"
        const val GROUP_PREFIX = "group-"

        /** 残す期間を過ぎたプライベートと、削除したグループのプロファイルを消す。どのプロファイルも使わないうちに呼ぶ。 */
        fun sweep(store: Store) = ProfileStore.getInstance().run {
            if (!store.settings.run { privateKeep.holds(privateUsedAt) }) store.update { it.copy(privateProfile = "") }
            val keep = store.settings.privateProfile
            allProfileNames.filter { it.startsWith(PRIVATE_PREFIX) && it != keep }.forEach { runCatching { deleteProfile(it) } }
            val done = store.settings.goneGroups.filter { runCatching { deleteProfile(GROUP_PREFIX + it) }.isSuccess }
            store.update { it.copy(goneGroups = it.goneGroups - done.toSet()) }
        }
    }
}
