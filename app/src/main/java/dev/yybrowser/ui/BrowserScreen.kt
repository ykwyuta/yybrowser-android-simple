package dev.yybrowser.ui

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.yybrowser.data.Bookmark
import dev.yybrowser.data.PrivateKeep
import dev.yybrowser.data.Credential
import dev.yybrowser.data.Sites
import dev.yybrowser.images.Downloads
import dev.yybrowser.images.Shots
import dev.yybrowser.web.Address
import dev.yybrowser.web.Ads
import dev.yybrowser.web.Ask
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Space
import dev.yybrowser.web.Tab
import kotlinx.coroutines.launch

enum class Screen { WEB, TABS, SETTINGS, PASSWORDS, DOWNLOADS, SAVED, NETWORK }

@Composable
fun Root(browser: Browser, downloads: Downloads, shots: Shots, lock: AppLock) {
    var screen by remember { mutableStateOf(Screen.WEB) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        for (text in browser.notices) {
            snackbar.currentSnackbarData?.dismiss()
            launch { snackbar.showSnackbar(text, withDismissAction = true) }
        }
    }
    Box(Modifier.fillMaxSize()) {
        val home = { screen = Screen.WEB }
        when (screen) {
            Screen.WEB -> WebScreen(browser, downloads, shots) { screen = it }
            Screen.TABS -> TabsScreen(browser, home)
            Screen.SETTINGS -> SettingsScreen(browser, lock::changeCode, home)
            Screen.PASSWORDS -> PasswordsScreen(browser, home)
            Screen.DOWNLOADS -> DownloadsScreen(downloads, home)
            Screen.SAVED -> SavedScreen(browser, home)
            Screen.NETWORK -> NetworkScreen(browser, home)
        }
        BackHandler(screen != Screen.WEB, home)
        if (downloads.active) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).safeDrawingPadding())
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 56.dp))
        AskDialogs(browser, downloads)
        Fullscreen(browser)
    }
}

@Composable
private fun WebScreen(browser: Browser, downloads: Downloads, shots: Shots, go: (Screen) -> Unit) {
    val tab = browser.current ?: return
    BackHandler(tab.canGoBack || browser.tabs.size > 1) { if (!tab.back()) browser.close(tab) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        key(tab) {
            TopBar(browser, tab)
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // タブの WebView を入れ物に付け替える
                AndroidView({ FrameLayout(it) }, Modifier.fillMaxSize()) { frame ->
                    if (tab.web.parent !== frame) {
                        (tab.web.parent as? ViewGroup)?.removeView(tab.web)
                        frame.addView(tab.web)
                    }
                }
                if (tab.url.isEmpty()) StartPage(browser, tab)
                if (tab.progress in 1..99) LinearProgressIndicator({ tab.progress / 100f }, Modifier.fillMaxWidth())
            }
        }
        LoginBar(browser, tab)
        ShotBar(shots)
        BottomBar(browser, downloads, shots, tab, go)
    }
}

@Composable
private fun TopBar(browser: Browser, tab: Tab) {
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(TextFieldValue()) }
    var shield by remember { mutableStateOf(false) }
    val store = browser.store
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            Modifier.weight(1f), RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.run { when (tab.space) {
                Space.Private -> secondaryContainer
                is Space.Group -> tertiaryContainer
                else -> surfaceContainerHighest
            } },
        ) {
            Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                // どのアカウントで見ているか分かるようにする
                if (!editing && tab.space is Space.Group) Text(
                    browser.label(tab.space), Modifier.padding(end = 8.dp).widthIn(max = 96.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
                if (!editing && tab.url.isNotEmpty()) {
                    val safe = tab.url.startsWith("https://")
                    Icon(if (safe) Icons.Filled.Lock else Icons.Filled.Warning, if (safe) "暗号化された接続" else "暗号化されていない接続", Modifier.padding(end = 8.dp).size(16.dp))
                }
                val color = MaterialTheme.colorScheme.onSurface
                BasicTextField(
                    if (editing) text else TextFieldValue(Ads.hostOf(tab.url).ifEmpty { tab.url }),
                    { if (editing) text = it },
                    Modifier.weight(1f).padding(vertical = 12.dp).onFocusChanged {
                        if (it.isFocused && !editing) text = TextFieldValue(tab.url, TextRange(0, tab.url.length))
                        editing = it.isFocused
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = color),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        val t = text.text
                        focus.clearFocus()
                        if (t.isNotBlank()) {
                            tab.load(Address.resolve(t, store.settings.safeSearch))
                            // 渡し先がないと、フォーカスがこの欄に戻ってキーボードが閉じない
                            tab.web.requestFocus()
                        }
                    }),
                    decorationBox = { inner ->
                        if ((editing && text.text.isEmpty()) || (!editing && tab.url.isEmpty())) {
                            Text(if (tab.space == Space.Private) "検索または URL（プライベート）" else "検索または URL", color = color.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        inner()
                    },
                )
                if (editing) {
                    IconButton({ text = TextFieldValue() }) { Icon(Icons.Filled.Close, "消す") }
                } else if (tab.url.isNotEmpty()) {
                    IconButton({ if (tab.progress < 100) tab.web.stopLoading() else tab.web.reload() }) {
                        if (tab.progress < 100) Icon(Icons.Filled.Close, "中止") else Icon(Icons.Filled.Refresh, "再読み込み")
                    }
                }
            }
        }
        Box {
            val host = Ads.hostOf(tab.url)
            val s = store.settings
            val on = s.adblock && !Ads.allowed(host, s.adAllow)
            TextButton({ shield = true }) { Text(if (on) "🛡 ${tab.blocked}" else "🛡 切") }
            DropdownMenu(shield, { shield = false }) {
                Text(
                    if (s.adblock) "このページで止めた数: ${tab.blocked}（規則 ${browser.ads.rules}）" else "広告ブロックは切です",
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                )
                DropdownMenuItem({ Text(if (s.adblock) "広告ブロックを切る" else "広告ブロックを入れる") }, {
                    shield = false
                    store.update { it.copy(adblock = !it.adblock) }
                    if (tab.url.isNotEmpty()) tab.web.reload()
                })
                if (s.adblock && host.isNotEmpty()) DropdownMenuItem({ Text(if (on) "$host では止めない" else "$host でも止める") }, {
                    shield = false
                    store.update { it.copy(adAllow = if (on) it.adAllow + host else it.adAllow.filterNot { a -> host == a || host.endsWith(".$a") }.toSet()) }
                    tab.web.reload()
                })
            }
        }
    }
}

/** ログインの欄があるページでの「入れる」と、送信した後の「保存する」。 */
@Composable
private fun LoginBar(browser: Browser, tab: Tab) {
    val vault = browser.app.vault
    val offer = browser.loginOffer
    val origin = Address.origin(tab.url)
    if (offer != null) {
        Bar("${offer.origin} の認証情報（${offer.user.ifEmpty { "名前なし" }}）を保存しますか？") {
            TextButton({
                browser.scope.launch { neverAsk(browser, offer.origin) }
                browser.loginOffer = null
            }) { Text("今後も聞かない") }
            TextButton({ browser.loginOffer = null }) { Text("しない") }
            TextButton({
                browser.loginOffer = null
                browser.scope.launch {
                    browser.withVault("認証情報を保存") { vault.put(Credential(offer.origin, offer.user, offer.password)) }
                        ?.let { browser.notice("安全な領域に保存しました") }
                }
            }) { Text("保存") }
        }
        return
    }
    val saved = browser.vaultIndex.entries.filter { it.origin == origin }
    if (!tab.hasLogin || origin == null) return
    var dismissed by remember(tab, tab.url) { mutableStateOf(false) }
    var making by remember(tab, tab.url) { mutableStateOf(false) }
    if (making) NewPasswordDialog(browser, tab, origin) { making = false }
    if (dismissed || (saved.isEmpty() && !tab.asksNewPassword)) return
    var choosing by remember(tab, tab.url) { mutableStateOf(false) }
    val fill = { user: String ->
        choosing = false
        browser.scope.launch {
            val c = browser.withVault("ログイン情報を入れる") { vault.all().filter { it.origin == origin && it.user == user } }?.firstOrNull() ?: return@launch
            browser.rememberFilled(c.origin, c.user, c.password)
            if (tab.fill(c.origin, c.user, c.password)) dismissed = true else browser.notice("ページが変わったため、入れませんでした")
        }
        Unit
    }
    Bar(if (saved.isEmpty()) "強いパスワードを作って保存できます" else "保存したログイン情報があります") {
        TextButton({ dismissed = true }) { Text("閉じる") }
        if (tab.asksNewPassword) TextButton({ making = true }) { Text("新しく作る") }
        if (saved.isNotEmpty()) Box {
            TextButton({ if (saved.size == 1) fill(saved[0].user) else choosing = true }) { Text("入れる") }
            DropdownMenu(choosing, { choosing = false }) {
                saved.forEach { e -> DropdownMenuItem({ Text(e.user.ifEmpty { "（名前なし）" }) }, { fill(e.user) }) }
            }
        }
    }
}

private suspend fun neverAsk(browser: Browser, origin: String) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { browser.app.vault.never(origin) }
    browser.refreshVault()
}

@Composable
private fun Bar(text: String, actions: @Composable () -> Unit) = Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.align(Alignment.End)) { actions() }
    }
}

@Composable
private fun BottomBar(browser: Browser, downloads: Downloads, shots: Shots, tab: Tab, go: (Screen) -> Unit) = Row(
    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
) {
    val each = Modifier.weight(1f)
    var menu by remember { mutableStateOf(false) }
    var site by remember { mutableStateOf<String?>(null) }
    site?.let { SiteDialog(browser, it) { site = null } }
    var shooting by remember { mutableStateOf<String?>(null) }
    shooting?.let { ShotDialog(browser, shots, it) { shooting = null } }
    var proxying by remember { mutableStateOf<String?>(null) }
    proxying?.let { SiteProxyDialog(browser, it) { proxying = null } }
    IconButton({ tab.web.goBack() }, each, enabled = tab.canGoBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
    IconButton({ tab.web.goForward() }, each, enabled = tab.canGoForward) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "進む") }
    IconButton({ browser.newTab(browser.beside(tab)) }, each) { Icon(Icons.Filled.Add, "新しいタブ") }
    TextButton({ go(Screen.TABS) }, each) { Text("タブ ${browser.tabs.size}", maxLines = 1) }
    Box(each, Alignment.Center) {
        IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "メニュー") }
        DropdownMenu(menu, { menu = false }) {
            @Composable
            fun item(text: String, action: () -> Unit) = DropdownMenuItem({ Text(text) }, { menu = false; action() })
            val store = browser.store
            if (Address.origin(tab.url) != null) {
                val marked = store.settings.bookmarks.any { it.url == tab.url }
                item(if (marked) "ブックマークから外す" else "ブックマークに追加") {
                    store.update { s ->
                        s.copy(bookmarks = if (marked) s.bookmarks.filterNot { it.url == tab.url } else s.bookmarks + Bookmark(tab.title.ifEmpty { tab.url }, tab.url))
                    }
                }
                item("共有") {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, tab.url)
                    // 共有先を選ぶ画面を出しただけではロックしない
                    browser.activity.startActivity(
                        android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                    )
                }
                item("キャッシュを使わずに再読み込み") { tab.reloadFresh() }
                item(if (tab.desktop) "スマートフォン版で表示" else "PC 版で表示") { tab.switchDesktop() }
                item("スクリーンショットを撮る") { shots.one(tab) }
                if (shots.run == null) Sites.clean(tab.url)?.let { host -> item("自動スクリーンショット") { shooting = host } }
                Sites.clean(tab.url)?.let { host -> item("このサイトの保存先") { site = store.settings.site(host)?.key ?: host } }
                // リバースプロキシの名前は、いつもこのブラウザが受ける
                if (browser.app.gateway.supported && !store.settings.network.hosts(Ads.hostOf(tab.url))) Sites.clean(tab.url)?.let { host -> item("このサイトのプロキシ") { proxying = host } }
                item("別のセッションで開く") { browser.ask = Ask.OpenIn(tab.url, tab.space) }
                HorizontalDivider()
            }
            for (space in listOf(Space.Private, Space.Normal) - browser.beside(tab)) item("${browser.label(space)}のタブを開く") { browser.newTab(space) }
            item(if (downloads.live > 0) "ダウンロード（残り ${downloads.live} 件）" else "ダウンロード") { go(Screen.DOWNLOADS) }
            item("画像をトリミング") { go(Screen.SAVED) }
            item("認証情報") { go(Screen.PASSWORDS) }
            item("プロキシと DNS") { go(Screen.NETWORK) }
            item("設定") { go(Screen.SETTINGS) }
            HorizontalDivider()
            item("プライベートのデータを消す") { browser.endPrivate(); browser.notice("プライベートのタブとデータを消しました") }
        }
    }
}

@Composable
private fun StartPage(browser: Browser, tab: Tab) {
    var renaming by remember { mutableStateOf<Bookmark?>(null) }
    Bookmarks(browser, tab) { renaming = it }
    renaming?.let { b ->
        var name by remember { mutableStateOf(b.title) }
        Dialog("ブックマークの名前", { renaming = null }, "変更", {
            browser.store.update { s -> s.copy(bookmarks = s.bookmarks.map { if (it.url == b.url) it.copy(title = name.trim()) else it }) }
            renaming = null
        }, enabled = name.isNotBlank()) {
            Field(name, { name = it }, "名前")
            Text(b.url, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Bookmarks(browser: Browser, tab: Tab, rename: (Bookmark) -> Unit) = LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
    item {
        Column(Modifier.padding(24.dp)) {
            Text(if (tab.space == Space.Normal) "通常のタブ" else browser.label(tab.space), style = MaterialTheme.typography.headlineSmall)
            Text(
                when (tab.space) {
                    Space.Private -> when (val keep = browser.store.settings.privateKeep) {
                        PrivateKeep.NONE -> "タブをすべて閉じるか、アプリを終えると、Cookie・保存データ・キャッシュを消します。"
                        else -> "ログインの状態を、最後に使ってから${keep.label.replace(" ", "")}間残します。今すぐ消すには、メニューの「プライベートのデータを消す」を選びます。"
                    } + "ダウンロードしたファイルとブックマークは残ります。"
                    is Space.Group -> "このグループのタブだけで Cookie とログインの状態を共有します。アプリを終えても残ります。"
                    else -> "Cookie とログインの状態を残します。"
                },
                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    items(browser.store.settings.bookmarks) { b ->
        ListItem(
            { Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            Modifier.clickable { tab.load(b.url) },
            supportingContent = { Text(b.url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingContent = { IconButton({ rename(b) }) { Icon(Icons.Filled.Edit, "名前を変える") } },
        )
    }
}

/** 動画の全画面。システムのバーも隠す。 */
@Composable
private fun Fullscreen(browser: Browser) {
    val view = browser.fullscreen
    val host = LocalView.current
    LaunchedEffect(view) {
        val bars = WindowCompat.getInsetsController(browser.activity.window, host)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (view != null) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
    }
    if (view == null) return
    BackHandler { browser.leaveFullscreen() }
    key(view) {
        AndroidView(
            { FrameLayout(it).apply { (view.parent as? ViewGroup)?.removeView(view); addView(view) } },
            Modifier.fillMaxSize().background(Color.Black), onRelease = { it.removeAllViews() },
        )
    }
}

/** 見出しと戻るボタンのある画面。 */
@Composable
fun Page(title: String, back: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(back)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            actions()
        }
        Box(Modifier.fillMaxSize()) { content() }
    }
