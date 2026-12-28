package dev.yybrowser.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.Credential
import dev.yybrowser.data.Sites
import dev.yybrowser.images.Downloads
import dev.yybrowser.images.Picture
import dev.yybrowser.images.PictureZip
import dev.yybrowser.web.Address
import dev.yybrowser.web.Ask
import dev.yybrowser.web.Browser
import kotlinx.coroutines.launch

@Composable
fun AskDialogs(browser: Browser, downloads: Downloads) {
    val ask = browser.ask ?: return
    val close = { browser.ask = null }
    when (ask) {
        is Ask.Context -> ContextMenu(browser, downloads, ask, close)
        is Ask.Download -> DownloadDialog(browser, downloads, ask, close)
        is Ask.OpenIn -> OpenInDialog(browser, ask, close)
        is Ask.External -> Confirm("ほかのアプリで開く", "このリンクをほかのアプリで開きますか？\n\n${ask.url.take(300)}", "開く", close) { browser.openExternal(ask.url) }
        is Ask.HttpAuth -> HttpAuth(browser, ask, close)
    }
}

/** ページがファイルを渡してきた。画像と、画像だけの zip なら、画像としてギャラリーにも保存できる。 */
@Composable
private fun DownloadDialog(browser: Browser, downloads: Downloads, ask: Ask.Download, close: () -> Unit) {
    val page = ask.tab.pageOf(ask.url)
    val dir = browser.store.settings.site(Sites.clean(page).orEmpty())?.let { "/${it.value}" }.orEmpty()
    val place = "端末の「ダウンロード$dir」"
    fun add(image: Boolean) { close(); downloads.add(ask.tab, ask.url, image, ask.name, ask.type) }
    val zip = PictureZip.likely(ask.name, ask.type)
    val unknown = Picture.unknown(ask.name, ask.type)
    if (!zip && !unknown && !Picture.likely(ask.name, ask.type)) {
        return Dialog("ダウンロード", close, "保存", { add(false) }) { Text("${ask.name} を${place}に保存しますか？") }
    }
    Dialog("ダウンロード", close, null) {
        Text(ask.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        if (zip) Text("中身がすべて画像なら、1 枚ずつ保存できます。", Modifier.padding(top = 8.dp))
        if (unknown) Text("種類が分からないファイルです。画像か、画像だけの zip なら、画像として保存できます。", Modifier.padding(top = 8.dp))
        val picture = (if (zip) "1 枚ずつ画像として" else "画像として") + "ギャラリーに保存" to true
        val plain = place + (if (zip) "に zip のまま保存" else "に保存") to false
        for ((label, image) in if (unknown) listOf(plain, picture) else listOf(picture, plain)) {
            Text(label, Modifier.fillMaxWidth().clickable { add(image) }.padding(vertical = 14.dp))
        }
    }
}

@Composable
private fun ContextMenu(browser: Browser, downloads: Downloads, ask: Ask.Context, close: () -> Unit) =
    Dialog(if (ask.image != null) "画像" else "リンク", close, null) {
        @Composable
        fun item(text: String, action: () -> Unit) =
            Text(text, Modifier.fillMaxWidth().clickable { close(); action() }.padding(vertical = 14.dp))
        Text((ask.link ?: ask.image).orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        fun copy(text: String) = browser.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("URL", text))
        ask.image?.let { src ->
            item("画像を保存") { downloads.add(ask.tab, src, image = true) }
            if (Address.origin(src) != null) {
                item("画像を新しいタブで開く") { browser.newTab(ask.tab.space, src, source = ask.tab.pageOf(src)) }
                item("画像の URL をコピー") { copy(src) }
            }
        }
        ask.link?.let { link ->
            if (Address.origin(link) != null) item("リンクを新しいタブで開く") { browser.newTab(ask.tab.space, link) }
            if (Address.origin(link) != null) item("リンクを別のセッションで開く") { browser.ask = Ask.OpenIn(link, ask.tab.space) }
            item("リンクの URL をコピー") { copy(link) }
        }
    }

@Composable
private fun HttpAuth(browser: Browser, ask: Ask.HttpAuth, close: () -> Unit) {
    var user by remember(ask) { mutableStateOf("") }
    var password by remember(ask) { mutableStateOf("") }
    var save by remember(ask) { mutableStateOf(false) }
    // サイトの名前だけでなく、認証の領域ごとに分けて保存する
    val origin = "basic://${ask.host}/${ask.realm}"
    val saved = browser.vaultIndex.entries.filter { it.origin == origin }
    Dialog("ログイン: ${ask.host}", { ask.handler.cancel(); close() }, "ログイン", {
        ask.handler.proceed(user, password)
        close()
        if (save) browser.scope.launch { browser.withVault("認証情報を保存") { browser.app.vault.put(Credential(origin, user, password)) } }
    }) {
        if (ask.realm.isNotEmpty()) Text("サイトからの説明: ${ask.realm}", style = MaterialTheme.typography.bodySmall)
        if (!ask.tab.url.startsWith("https://")) Text("この接続は暗号化されていません", color = MaterialTheme.colorScheme.error)
        saved.forEach { e ->
            TextButton({
                browser.scope.launch {
                    browser.withVault("ログイン情報を入れる") { browser.app.vault.all().filter { it.origin == origin && it.user == e.user } }
                        ?.firstOrNull()?.let { user = it.user; password = it.password }
                }
            }) { Text("保存した「${e.user}」を使う") }
        }
        Field(user, { user = it }, "ユーザー名")
        SecretField(password, { password = it }, "パスワード")
        CheckRow("安全な領域に保存する", save) { save = it }
    }
}

