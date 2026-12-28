package dev.yybrowser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.ShotChange
import dev.yybrowser.data.ShotRule
import dev.yybrowser.data.Sites
import dev.yybrowser.images.Shots
import dev.yybrowser.web.Ads
import dev.yybrowser.web.Browser

/** 自動スクリーンショットを始める。[host] は見ているサイト。 */
@Composable
fun ShotDialog(browser: Browser, shots: Shots, host: String, close: () -> Unit) {
    val store = browser.store
    val focus = LocalFocusManager.current
    val last = remember { store.settings.shot }
    var name by remember { mutableStateOf(host) }
    var limit by remember { mutableStateOf("${last.limit}") }
    var seconds by remember { mutableStateOf("${last.seconds}") }
    var change by remember { mutableStateOf(last.change) }
    val domain = Sites.clean(name)
    val here = domain != null && Sites.within(Ads.hostOf(browser.current?.url.orEmpty()), domain)
    val rule = ShotRule(limit.toIntOrNull() ?: 0, seconds.toIntOrNull() ?: 0, change)
    val counts = rule.limit in ShotRule.LIMITS
    val waits = rule.seconds in ShotRule.SECONDS
    Dialog("自動スクリーンショット", close, "始める", {
        close()
        // キーボードが出ていると、見えている範囲が狭くなる
        focus.clearFocus()
        browser.current?.web?.requestFocus()
        store.update { it.copy(shot = rule) }
        shots.start(domain!!, rule)
    }, enabled = here && counts && waits) {
        Text("このドメインのページを見ている間、画面が変わるたびに、見えている範囲を撮ります。", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
        Field(name, { name = it }, "ドメイン（サブドメインも含む）", keyboard = KeyboardType.Uri, error = if (here) null else "見ているページのドメインを入れてください")
        Field(limit, { limit = it }, "上限の枚数", keyboard = KeyboardType.Number, error = if (counts) null else "${ShotRule.LIMITS.first}～${ShotRule.LIMITS.last} の数字を入れてください")
        Field(seconds, { seconds = it }, "終えるまでの時間（秒）", keyboard = KeyboardType.Number, error = if (waits) null else "${ShotRule.SECONDS.first}～${ShotRule.SECONDS.last} の数字を入れてください")
        Text("この時間、ページが変わらないか、元のドメインに戻らなければ終えます。", style = MaterialTheme.typography.bodySmall)
        Text("撮り直す変化の大きさ", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
        for (c in ShotChange.entries) Row(Modifier.fillMaxWidth().clickable { change = c }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(change == c, { change = c })
            Text(c.label)
        }
        Text("ギャラリーに保存します。", style = MaterialTheme.typography.bodySmall)
    }
}

/** 自動で撮っている間の帯。ページの写しには入らない。 */
@Composable
fun ShotBar(shots: Shots) {
    val run = shots.run ?: return
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "📷 ${run.taken} / ${run.rule.limit} 枚・${run.domain}${if (run.away) " の外" else ""}（あと ${run.left} 秒）",
                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodySmall,
            )
            TextButton(shots::stop) { Text("止める") }
        }
    }
}
