package dev.yybrowser.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.yybrowser.core.Native
import dev.yybrowser.data.Backup
import dev.yybrowser.data.Credentials
import dev.yybrowser.data.Vault
import dev.yybrowser.web.Browser
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 認証情報のバックアップ・復元・CSV の取り込み。 */
class Transfer(private val browser: Browser) {
    private sealed interface Step {
        object NewPassword : Step
        class OldPassword(val file: ByteArray) : Step
        class Review(val from: Backup, val difference: Credentials.Difference, val csv: Uri?, val skipped: Int, val repeated: Int) : Step
        class DeleteCsv(val uri: Uri) : Step
    }

    private class Sealed(val bytes: ByteArray, val revision: Int)

    private var step by mutableStateOf<Step?>(null)
    private var error by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var sealed: Sealed? = null
    private var csv = false
    lateinit var create: ManagedActivityResultLauncher<String, Uri?>
    lateinit var open: ManagedActivityResultLauncher<Array<String>, Uri?>
    private val resolver = browser.activity.contentResolver
    private val vault = browser.app.vault

    fun export() = show(Step.NewPassword)

    fun pick(csv: Boolean) {
        this.csv = csv
        runCatching { open.launch(arrayOf("*/*")) }.onFailure { browser.notice("ファイルを選ぶ画面を開けません") }
    }

    private fun show(s: Step?) {
        error = null
        step = s
    }

    private fun work(block: suspend CoroutineScope.() -> Unit) {
        if (busy) return
        busy = true
        error = null
        browser.scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 入力の画面を開いていれば、その中に出す
                if (step != null) error = e.message ?: "失敗しました" else browser.notice(e.message ?: "失敗しました")
            } finally {
                busy = false
            }
        }
    }

    private fun seal(password: String) = work {
        val (backup, revision) = browser.withVault("バックアップを作る") { vault.snapshot() } ?: return@work
        val bytes = withContext(Dispatchers.Default) {
            val data = Vault.json.encodeToString(backup).toByteArray()
            Native.sealBackup(password, data).also {
                if (!Native.openBackup(password, it).contentEquals(data)) throw IOException("暗号化したものを元に戻せません")
            }
        }
        sealed = Sealed(bytes, revision)
        show(null)
        runCatching { create.launch("yybrowser-${LocalDate.now()}.yybackup") }.onFailure { browser.notice("保存先を選ぶ画面を開けません") }
    }

    fun write(uri: Uri?) {
        val s = sealed
        sealed = null
        if (uri == null) return browser.notice("バックアップは作っていません")
        if (s == null) return browser.notice("バックアップを作れませんでした。もう一度やり直してください")
        work {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    resolver.openOutputStream(uri, "wt")!!.use { it.write(s.bytes) }
                    read(uri).contentEquals(s.bytes)
                }.getOrDefault(false)
            }
            if (!written) throw IOException("バックアップを書き込めたか確かめられません。別の場所でやり直してください")
            withContext(Dispatchers.IO) { vault.markBackedUp(s.revision) }
            browser.refreshVault()
            browser.notice("バックアップを保存しました")
        }
    }

    private fun read(uri: Uri): ByteArray = resolver.openInputStream(uri)?.use { it.readUpTo(LIMIT + 1) }
        ?.also { if (it.size > LIMIT) throw IOException("ファイルが大きすぎます") } ?: throw IOException("ファイルを読めません")

    fun opened(uri: Uri?) {
        uri ?: return
        work {
            val bytes = withContext(Dispatchers.IO) { read(uri) }
            if (!csv) return@work show(Step.OldPassword(bytes))
            val c = Credentials.fromCsv(bytes.decodeToString())
            if (c.credentials.isEmpty()) throw IOException("取り込める認証情報がありません")
            review(Backup(c.credentials), uri, c.skipped, c.repeated)
        }
    }

    private fun unseal(file: ByteArray, password: String) = work {
        val backup = withContext(Dispatchers.Default) { Vault.json.decodeFromString<Backup>(Native.openBackup(password, file).decodeToString()) }
        review(backup, null, 0, 0)
    }

    private suspend fun review(from: Backup, csv: Uri?, skipped: Int, repeated: Int) {
        val d = browser.withVault("認証情報を取り込む") { Credentials.compare(vault.all(), from.credentials) } ?: return
        show(Step.Review(from, d, csv, skipped, repeated))
    }

    private fun merge(s: Step.Review, replace: Boolean) = work {
        browser.withVault("認証情報を取り込む") { vault.merge(s.from, replace) } ?: return@work
        browser.notice("取り込みました（追加 ${s.difference.added} 件${if (replace) "、置き換え ${s.difference.conflicts} 件" else ""}）")
        show(s.csv?.let { Step.DeleteCsv(it) })
    }

    private fun delete(uri: Uri) = work {
        show(null)
        val gone = withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false) }
        browser.notice(if (gone) "CSV を消しました" else "ここからは消せません。ファイルのアプリで CSV を消してください")
    }

    @Composable
    fun Dialogs() {
        val dismiss = { if (!busy) show(null) }
        when (val s = step) {
            null -> {}
            Step.NewPassword -> {
                var a by remember { mutableStateOf("") }
                var b by remember { mutableStateOf("") }
                Dialog("バックアップを作る", dismiss, "保存先を選ぶ", { seal(a) }, enabled = !busy && a.length >= MIN_PASSWORD && a == b) {
                    Text("バックアップ専用のパスワードを決めてください。忘れると、だれにも元に戻せません。このスマートフォンの外にも控えてください。")
                    SecretField(a, { a = it }, "パスワード（$MIN_PASSWORD 文字以上）", error = error)
                    SecretField(b, { b = it }, "もう一度", error = if (b.isNotEmpty() && a != b) "同じではありません" else null)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            is Step.OldPassword -> {
                var a by remember { mutableStateOf("") }
                Dialog("バックアップから復元", dismiss, "開く", { unseal(s.file, a) }, enabled = !busy && a.isNotEmpty()) {
                    SecretField(a, { a = it; error = null }, "バックアップのパスワード", error = error)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            is Step.Review -> {
                var replace by remember { mutableStateOf(false) }
                val d = s.difference
                Dialog("取り込む", dismiss, "取り込む", { merge(s, replace) }, enabled = !busy) {
                    Text("新しく加えるもの: ${d.added} 件\nすでに同じもの: ${d.same} 件\nパスワードが違うもの: ${d.conflicts} 件")
                    if (s.repeated > 0) Text("CSV の中で、同じサイト・同じ名前なのにパスワードが違う行が ${s.repeated} 件ありました。先にあるほうだけを取り込みます。")
                    if (s.skipped > 0) Text("アプリ用のものや、パスワードのない ${s.skipped} 件は取り込みません。")
                    if (d.conflicts > 0) {
                        CheckRow("違うものは、取り込むほうに置き換える", replace) { replace = it }
                        Text(if (replace) "今のパスワードは「1 つ前のパスワード」として残ります。" else "違うものは、今のまま変えません。")
                    }
                    error?.let { Text(it) }
                }
            }
            is Step.DeleteCsv -> Dialog("CSV を消しますか？", dismiss, "消す", { delete(s.uri) }, dismiss = "残す") {
                Text("取り込みは終わりました。CSV は暗号化されておらず、だれでもパスワードを読めます。ほかで使わなければ消してください。")
            }
        }
    }

    private companion object {
        const val MIN_PASSWORD = 12
        const val LIMIT = 20 shl 20
    }
}

/** InputStream.readNBytes は Android 13 から */
private fun java.io.InputStream.readUpTo(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

@Composable
fun rememberTransfer(browser: Browser): Transfer {
    val t = remember { Transfer(browser) }
    t.create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { t.write(it) }
    t.open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { t.opened(it) }
    return t
}
