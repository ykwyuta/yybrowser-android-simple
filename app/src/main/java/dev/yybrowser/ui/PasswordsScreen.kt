package dev.yybrowser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.Credential
import dev.yybrowser.data.Credentials
import dev.yybrowser.web.Address
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Tab
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 編集の対象。[old] がなければ追加 */
private class Editing(val old: Credential?)

@Composable
fun PasswordsScreen(browser: Browser, back: () -> Unit) {
    var editing by remember { mutableStateOf<Editing?>(null) }
    var query by remember { mutableStateOf("") }
    var onlyReused by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val transfer = rememberTransfer(browser)
    val vault = browser.app.vault
    val index = browser.vaultIndex
    Page("認証情報", back, {
        IconButton({ editing = Editing(null) }) { Icon(Icons.Filled.Add, "追加") }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "バックアップと取り込み") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("バックアップを作る") }, { menu = false; transfer.export() }, enabled = index.entries.isNotEmpty())
                DropdownMenuItem({ Text("バックアップから復元") }, { menu = false; transfer.pick(csv = false) })
                DropdownMenuItem({ Text("CSV を取り込む（Google など）") }, { menu = false; transfer.pick(csv = true) })
            }
        }
    }) {
        val reused = index.entries.count { it.reused }
        val words = query.trim()
        val entries = index.entries.filter {
            (!onlyReused || reused == 0 || it.reused) && (it.origin.contains(words, true) || it.user.contains(words, true))
        }.sortedWith(compareBy({ it.origin.substringAfter("://").removePrefix("www.") }, { it.user }))
        LazyColumn {
            item {
                Text(
                    if (index.entries.isEmpty()) "まだありません。サイトにログインすると、保存するか聞きます。右上のメニューから、Google などの CSV やバックアップを取り込めます。"
                    else "端末の安全な領域の鍵で暗号化しています。見るには指紋や画面ロックでの確認が要ります。",
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            if (index.needsBackup) item {
                Notice(
                    if (index.backupAt == 0L) "まだバックアップがありません。機種変更や画面ロックの解除で、すべて読めなくなります。"
                    else "${DateFormat.getDateInstance().format(Date(index.backupAt))} のバックアップの後に、変更があります。",
                    "バックアップ",
                ) { transfer.export() }
            }
            if (reused > 0) item {
                Notice("ほかのサイトと同じパスワードが $reused 件あります。1 か所で漏れると、ほかにも入られます。", if (onlyReused) "すべて見る" else "それだけ見る") {
                    onlyReused = !onlyReused
                }
            }
            if (index.entries.isNotEmpty()) item {
                Field(query, { query = it }, "サイトや名前で探す", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            if (entries.isEmpty() && index.entries.isNotEmpty()) item { Text("見つかりません", Modifier.padding(20.dp)) }
            items(entries) { e ->
                ListItem(
                    { Text(e.origin) },
                    Modifier.clickable {
                        browser.scope.launch {
                            browser.withVault("認証情報を見る") { vault.all().filter { it.origin == e.origin && it.user == e.user } }
                                ?.firstOrNull()?.let { editing = Editing(it) }
                        }
                    },
                    supportingContent = { Text(e.user.ifEmpty { "（名前なし）" }) },
                    trailingContent = if (e.reused) { { Text("使い回し", color = MaterialTheme.colorScheme.error) } } else null,
                )
            }
        }
    }
    transfer.Dialogs()
    editing?.let { Editor(browser, it.old) { editing = null } }
}

@Composable
private fun Notice(text: String, action: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick) { Text(action) }
}

@Composable
private fun Editor(browser: Browser, old: Credential?, close: () -> Unit) {
    val vault = browser.app.vault
    var origin by remember { mutableStateOf(old?.origin ?: "https://") }
    var user by remember { mutableStateOf(old?.user.orEmpty()) }
    var password by remember { mutableStateOf(old?.password.orEmpty()) }
    var note by remember { mutableStateOf(old?.note.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var generating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val site = old?.origin ?: Address.origin(origin.trim())
    fun copy(text: String) {
        browser.app.clip.copySecret(text)
        browser.notice("コピーしました。1 分後に消します")
    }
    Dialog(old?.origin ?: "認証情報の追加", close, "保存", {
        browser.scope.launch {
            val saved = browser.withVault("認証情報を保存") {
                vault.edit(old, Credential(site!!, user, password, note, old?.previous.orEmpty()))
            } ?: return@launch
            if (saved) close() else error = "このサイトには、同じ名前の認証情報がすでにあります"
        }
    }, enabled = password.isNotEmpty() && site != null) {
        if (old == null) Field(origin, { origin = it }, "サイト", hint = "https://example.com")
        Field(user, { user = it; error = null }, "ユーザー名", error = error)
        SecretField(password, { password = it }, "パスワード")
        Row {
            TextButton({ copy(password) }, enabled = password.isNotEmpty()) { Text("コピー") }
            TextButton({ generating = true }) { Text("強いものを作る") }
        }
        OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("メモ") }, maxLines = 5)
        if (old != null) {
            if (old.previous.isNotEmpty()) TextButton({ copy(old.previous) }) { Text("1 つ前のパスワードをコピー") }
            TextButton({ deleting = true }) { Text("この認証情報を消す") }
        }
    }
    if (generating) GeneratorDialog("パスワードを作る", "使う", { generating = false }) { password = it; generating = false }
    if (deleting && old != null) Confirm("削除", "${old.origin} の認証情報を消しますか？ 元に戻せません。", "消す", { deleting = false }) {
        close()
        browser.scope.launch { browser.withVault("認証情報を消す") { vault.remove(old.origin, old.user) } }
    }
}

@Composable
private fun GeneratorDialog(
    title: String, action: String, onDismiss: () -> Unit, extra: @Composable () -> Unit = {}, onUse: (String) -> Unit,
) {
    var length by remember { mutableIntStateOf(20) }
    var symbols by remember { mutableStateOf(true) }
    var round by remember { mutableIntStateOf(0) }
    val password = remember(length, symbols, round) { Credentials.generate(length, symbols) }
    Dialog(title, onDismiss, action, { onUse(password) }) {
        SelectionContainer { Text(password, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium) }
        TextButton({ round++ }) { Text("作り直す") }
        Text("長さ $length 文字")
        Slider(length.toFloat(), { length = it.roundToInt() }, valueRange = 8f..64f)
        CheckRow("記号も使う（${Credentials.SYMBOLS}）", symbols) { symbols = it }
        extra()
    }
}

/** 開いているページのために新しいパスワードを作る。送信がうまく拾えなくても失わないよう、入れる前に保存する。 */
@Composable
fun NewPasswordDialog(browser: Browser, tab: Tab, origin: String, close: () -> Unit) {
    var user by remember { mutableStateOf("") }
    LaunchedEffect(tab) { tab.loginName().let { if (user.isEmpty()) user = it } }
    GeneratorDialog("新しいパスワード", "保存して入れる", close, {
        Field(user, { user = it }, "ユーザー名（分かれば）")
        Text("$origin の認証情報として保存してから、ページの欄に入れます。", style = MaterialTheme.typography.bodySmall)
    }) { password ->
        close()
        browser.scope.launch {
            browser.withVault("新しいパスワードを保存") { browser.app.vault.put(Credential(origin, user.trim(), password)) } ?: return@launch
            browser.rememberFilled(origin, user.trim(), password)
            browser.notice(if (tab.fillNew(origin, password)) "保存して、欄に入れました" else "保存しました。欄には入れられなかったので、「認証情報」からコピーしてください")
        }
    }
}
