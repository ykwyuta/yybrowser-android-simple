package dev.yybrowser.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.Sites
import dev.yybrowser.images.Downloads
import dev.yybrowser.web.Browser

/** ダウンロードの待ち行列。新しく足したものは下に並ぶ。 */
@Composable
fun DownloadsScreen(downloads: Downloads, back: () -> Unit) = Page("ダウンロード", back) {
    val jobs = downloads.jobs
    LazyColumn {
        item {
            Row(Modifier.padding(horizontal = 8.dp)) {
                val broken = jobs.filter { it.state == Downloads.State.FAILED || it.state == Downloads.State.STOPPED }
                TextButton({ downloads.retry(broken) }, enabled = broken.isNotEmpty()) { Text("すべて再試行") }
                TextButton({ downloads.forget(jobs.filter { it.state == Downloads.State.DONE }) }, enabled = jobs.any { it.state == Downloads.State.DONE }) { Text("済んだものを外す") }
            }
            if (jobs.isEmpty()) Text("ダウンロードはありません", Modifier.padding(20.dp))
        }
        items(jobs) { job ->
            ListItem(
                { Text(job.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                overlineContent = { Text(listOf(job.site, if (job.image) "ギャラリーに保存" else "「ダウンロード」に保存").filter { it.isNotEmpty() }.joinToString("・"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    Column {
                        val context = LocalContext.current
                        fun size(n: Long) = Formatter.formatShortFileSize(context, n)
                        val active = job.state == Downloads.State.ACTIVE
                        val amount = if (!active || job.received == 0L) "" else size(job.received) + if (job.total > 0) " / ${size(job.total)}" else ""
                        Text(
                            when {
                                // 一部だけ保存して終わったことも分かるようにする
                                job.count > 0 && job.state != Downloads.State.DONE ->
                                    (if (job.state == Downloads.State.FAILED) "${job.state.label}: ${job.note}" else job.note.ifEmpty { job.state.label }) + "・${job.done} / ${job.count} 枚"
                                job.state == Downloads.State.FAILED -> "${job.state.label}: ${job.note}"
                                else -> listOf(job.note.ifEmpty { job.state.label }, amount).filter { it.isNotEmpty() }.joinToString("・")
                            },
                            color = if (job.state == Downloads.State.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (active && (job.count > 0 || job.total > 0)) LinearProgressIndicator({ if (job.count > 0) job.done.toFloat() / job.count else job.received.toFloat() / job.total }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                },
                trailingContent = {
                    Row {
                        if (job.asFile) TextButton({ downloads.saveAsFile(job) }) { Text("そのまま保存") }
                        if (job.live) TextButton({ downloads.stop(job) }, enabled = !job.stop) { Text("止める") }
                        else {
                            if (job.state != Downloads.State.DONE && !job.asFile) TextButton({ downloads.retry(listOf(job)) }) { Text("再試行") }
                            TextButton({ downloads.forget(listOf(job)) }) { Text("外す") }
                        }
                    }
                },
            )
        }
    }
}

/** サイトの保存先のフォルダを決める。[initial] は設定のあるサイトか、見ているサイト。空なら入力から始める。 */
@Composable
fun SiteDialog(browser: Browser, initial: String, close: () -> Unit) {
    val store = browser.store
    val old = remember { store.settings.sites[initial] }
    var name by remember { mutableStateOf(initial) }
    var dir by remember { mutableStateOf(old.orEmpty()) }
    val site = Sites.clean(name)
    val taken = site != null && site != initial && site in store.settings.sites
    val folder = Sites.folder(dir)
    Dialog("サイトの保存先", close, "決める", {
        store.update { it.copy(sites = it.sites - initial + (site!! to folder)) }
        close()
        browser.notice("$site の保存先を決めました")
    }, enabled = site != null && !taken && folder.isNotEmpty()) {
        Field(
            name, { name = it }, "サイトのドメイン", keyboard = KeyboardType.Uri, hint = "example.com",
            error = if (name.isBlank()) null else if (site == null) "ドメインを入れてください" else if (taken) "このサイトの設定はもうあります" else null,
        )
        Field(dir, { dir = it }, "端末のフォルダ", Modifier.padding(top = 8.dp))
        Text(
            "このドメインとサブドメインのページから保存する画像とファイルを、ギャラリーと「ダウンロード」の中の、この名前のフォルダに入れます。",
            style = MaterialTheme.typography.bodySmall,
        )
        if (old != null) TextButton({ store.update { it.copy(sites = it.sites - initial) }; close() }) { Text("このサイトの設定を消す") }
    }
}
