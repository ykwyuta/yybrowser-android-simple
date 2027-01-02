package dev.yybrowser.ui

import android.view.autofill.AutofillManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.FilterList
import dev.yybrowser.data.PrivateKeep
import dev.yybrowser.web.Address
import dev.yybrowser.web.Browser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Composable
fun SettingsScreen(browser: Browser, changeCode: () -> Unit, back: () -> Unit) = Page("設定", back) {
    val store = browser.store
    val s = store.settings
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 80.dp)) {
        Section("プライバシー")
        SwitchRow("プライベートを既定にする", s.privateByDefault, "新しいタブを、プライベートのタブで開きます") { v -> store.update { it.copy(privateByDefault = v) } }
        Text("プライベートのログインを残す期間", Modifier.padding(top = 8.dp))
        Text("タブを閉じてもアプリを終えても、最後に使ってからこの間は、Cookie と保存データを残します。期間を過ぎたものは、次に開いたときに消します。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PrivateKeep.entries.forEach { k ->
            Row(Modifier.fillMaxWidth().clickable { browser.keepPrivate(k) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(s.privateKeep == k, { browser.keepPrivate(k) })
                Text(k.label)
            }
        }
        OutlinedButton({ browser.wipeNormal(); browser.notice("通常のタブの Cookie と保存データを消しました") }) { Text("通常のタブのデータを消す") }

        Section("アプリのロック")
        Text("開くたび、またほかのアプリから戻るたびに、指紋か顔で確かめます。どちらもだめなときは 8 桁のコードで開きます。", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(changeCode) { Text("8 桁のコードを変える") }

        Section("パスワード")
        SwitchRow("端末のパスワードマネージャーを使う", s.systemAutofill, "ログインの欄で、Android の設定で選んだサービス（Google など）の候補を出します。サイトの名前と欄の内容がそのサービスに渡ります。入れたときは、新しく開いたタブから働きます") { v ->
            store.update { it.copy(systemAutofill = v) }
            // 切る前に受け取った候補も残さない
            if (!v) browser.activity.getSystemService(AutofillManager::class.java)?.cancel()
        }

        Section("表示")
        SwitchRow("グレースケールで表示", s.grayscale, "ページも画像も動画も、アプリの画面をすべて白黒の濃淡で見せます。保存する画像の色は変わりません") { v ->
            store.update { it.copy(grayscale = v) }
            Grayscale.apply(store.settings)
        }
        if (s.grayscale) SwitchRow("白黒を反転する", s.grayscaleInvert, "白い所を黒く、黒い所を白く見せます。写真や動画も反転します。保存する画像は変わりません") { v ->
            store.update { it.copy(grayscaleInvert = v) }
            Grayscale.apply(store.settings)
        }

        Section("音")
        SwitchRow("音を鳴らす", s.sound, "切っている間は、どのページの音も鳴りません") { v ->
            store.update { it.copy(sound = v) }
            browser.applySound()
        }

        Section("検索（DuckDuckGo）")
        SwitchRow("セーフサーチ", s.safeSearch, "検索結果から成人向けのものを除きます。切っている間は除きません") { v -> store.update { it.copy(safeSearch = v) } }

        AdSettings(browser)
        SiteSettings(browser)
    }
}

@Composable
internal fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 16.dp))
    Text(title, Modifier.padding(top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun AdSettings(browser: Browser) {
    val store = browser.store
    val s = store.settings
    val ads = browser.ads
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    fun change(lists: List<FilterList>) {
        store.update { it.copy(lists = lists) }
        ads.update(force = false)
    }
    Section("広告ブロック")
    SwitchRow("広告と追跡を止める", s.adblock, "規則 ${ads.rules}" + if (ads.updating) "・更新しています" else "") { v -> store.update { it.copy(adblock = v) } }
    s.lists.forEach { l ->
        // 更新が終わったら読み直す
        val detail = remember(l, ads.updating, ads.rules) { describe(ads.state(l.url)) }
        SwitchRow(l.name, l.enabled, detail) { v -> change(s.lists.map { if (it.url == l.url) it.copy(enabled = v) else it }) }
        if (dev.yybrowser.data.DEFAULT_LISTS.none { it.url == l.url }) TextButton({ change(s.lists.filterNot { it.url == l.url }) }) { Text("「${l.name}」を外す") }
    }
    OutlinedButton({ ads.update(force = true) }, enabled = !ads.updating) { Text("今すぐ更新") }
    Field(name, { name = it }, "足すリストの名前")
    Field(url, { url = it }, "足すリストの URL")
    TextButton({ change(s.lists + FilterList(name.trim(), url.trim())); name = ""; url = "" }, enabled = name.isNotBlank() && Address.origin(url.trim()) != null && s.lists.none { it.url == url.trim() }) { Text("リストを足す") }
    if (s.adAllow.isNotEmpty()) {
        Text("広告を止めないサイト", style = MaterialTheme.typography.titleSmall)
        s.adAllow.forEach { h ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(h, Modifier.weight(1f))
                TextButton({ store.update { it.copy(adAllow = it.adAllow - h) } }) { Text("外す") }
            }
        }
    }
}

private fun describe(state: String): String {
    val v = Json.parseToJsonElement(state).jsonObject
    fun text(k: String) = v[k]?.jsonPrimitive?.content.orEmpty()
    val at = text("fetched").toLongOrNull() ?: 0
    val got = if (at == 0L) "まだ取得していません" else "規則 ${text("rules")}・${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(at * 1000)} に取得"
    return if (text("error").isEmpty()) got else "$got・失敗: ${text("error")}"
}

@Composable
private fun SiteSettings(browser: Browser) {
    val s = browser.store.settings
    Section("サイト別の保存先")
    Text("保存した画像とファイルを、サイトごとのフォルダに分けます。見ているページのドメインで決めます。画像が別のドメインにあっても、ページのほうを使います。サブドメインも含みます。", style = MaterialTheme.typography.bodySmall)
    var site by remember { mutableStateOf<String?>(null) }
    s.sites.toSortedMap().forEach { (host, rule) ->
        Column(Modifier.fillMaxWidth().clickable { site = host }.padding(vertical = 10.dp)) {
            Text(host)
            Text("端末のフォルダ: $rule", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    OutlinedButton({ site = "" }) { Text("サイトを足す") }
    site?.let { SiteDialog(browser, it) { site = null } }
}
