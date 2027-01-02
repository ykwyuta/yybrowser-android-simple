package dev.yybrowser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.Groups
import dev.yybrowser.data.SessionGroup
import dev.yybrowser.web.Ads
import dev.yybrowser.web.Ask
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Space

/** タブの一覧。Cookie を共有するものどうしをまとめて見せる。 */
@Composable
fun TabsScreen(browser: Browser, back: () -> Unit) {
    var making by remember { mutableStateOf(false) }
    if (making) GroupName(browser, null, { making = false }) { name -> browser.newTab(browser.addGroup(name)); back() }
    Page("タブ", back, { TextButton({ making = true }) { Text("グループを作る") } }) {
        val groups = browser.store.settings.groups
        val fixed = listOf(Space.Private, Space.Normal).filter { s -> browser.tabs.any { it.space == s } }
        LazyColumn {
            for (space in fixed + groups.map { Space.Group(it.id) }) {
                val tabs = browser.tabs.filter { it.space == space }
                item(space.toString()) { Header(browser, space, groups.firstOrNull { space == Space.Group(it.id) }, tabs.size, back) }
                items(tabs) { t ->
                    ListItem(
                        { Text(t.title.ifEmpty { t.url.ifEmpty { "新しいタブ" } }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        Modifier.clickable { browser.select(t); back() },
                        overlineContent = if (t === browser.current) { { Text("表示中") } } else null,
                        supportingContent = { Text(Ads.hostOf(t.url), maxLines = 1) },
                        trailingContent = { IconButton({ browser.close(t) }) { Icon(Icons.Filled.Close, "閉じる") } },
                    )
                }
            }
            item {
                Text(
                    "グループの中のタブだけで Cookie とログインの状態を共有します。同じサイトに別のアカウントで同時にログインするときは、アカウントごとにグループを作ってください。",
                    Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private enum class Doing { RENAME, PROXY, CLEAR, REMOVE }

@Composable
private fun Header(browser: Browser, space: Space, group: SessionGroup?, count: Int, back: () -> Unit) {
    val name = browser.label(space)
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "$name（$count）", Modifier.weight(1f).padding(vertical = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        )
        IconButton({ browser.newTab(space); back() }) { Icon(Icons.Filled.Add, "「$name」で新しいタブ") }
        if (group == null) return@Row
        var menu by remember { mutableStateOf(false) }
        var doing by remember { mutableStateOf<Doing?>(null) }
        val done = { doing = null }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "「$name」の操作") }
            DropdownMenu(menu, { menu = false }) {
                @Composable
                fun item(text: String, what: Doing) = DropdownMenuItem({ Text(text) }, { menu = false; doing = what })
                item("名前を変える", Doing.RENAME)
                if (browser.app.gateway.supported) item("プロキシ", Doing.PROXY)
                item("ログインとデータを消す", Doing.CLEAR)
                item("グループを削除", Doing.REMOVE)
            }
        }
        when (doing) {
            Doing.RENAME -> GroupName(browser, group, done) { browser.renameGroup(group.id, it) }
            Doing.PROXY -> SpaceProxyDialog(browser, space, done)
            Doing.CLEAR -> Confirm(
                "ログインとデータを消す", "「$name」のタブをすべて閉じ、Cookie・ログインの状態・保存データを消します。グループは残ります。", "消す", done,
            ) { browser.clearGroup(group.id); browser.notice("「$name」のデータを消しました") }
            Doing.REMOVE -> Confirm(
                "グループを削除", "「$name」のタブをすべて閉じ、Cookie・ログインの状態・保存データも消します。元に戻せません。", "削除", done,
            ) { browser.removeGroup(group.id); browser.notice("「$name」を削除しました") }
            null -> {}
        }
    }
}

/** グループの名前を決める。[group] が null なら新しく作る。 */
@Composable
private fun GroupName(browser: Browser, group: SessionGroup?, close: () -> Unit, done: (String) -> Unit) {
    var name by remember { mutableStateOf(group?.name.orEmpty()) }
    val problem = Groups.problem(name, browser.store.settings.groups, group?.id)
    Dialog(
        if (group == null) "グループを作る" else "グループの名前", close, if (group == null) "作る" else "変更",
        { close(); done(name.trim()) }, enabled = name.isNotBlank() && problem == null,
    ) {
        if (group == null) Text("このグループのタブだけで Cookie とログインの状態を共有します。アプリを終えても残ります。", Modifier.padding(bottom = 8.dp))
        Field(name, { name = it }, "名前", hint = "例: 仕事用", error = problem)
    }
}

/** 同じページを、別のアカウントで開く。 */
@Composable
fun OpenInDialog(browser: Browser, ask: Ask.OpenIn, close: () -> Unit) {
    var making by remember(ask) { mutableStateOf(false) }
    if (making) return GroupName(browser, null, close) { browser.newTab(browser.addGroup(it), ask.url) }
    Dialog("別のセッションで開く", close, null) {
        Text(ask.url, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        @Composable
        fun item(text: String, action: () -> Unit) = Text(text, Modifier.fillMaxWidth().clickable(onClick = action).padding(vertical = 14.dp))
        for (space in browser.store.settings.groups.map { Space.Group(it.id) } + Space.Private + Space.Normal) {
            if (space != ask.from) item(browser.label(space)) { close(); browser.newTab(space, ask.url) }
        }
        item("新しいグループを作る…") { making = true }
    }
}
