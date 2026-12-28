package dev.yybrowser.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.yybrowser.App
import dev.yybrowser.BuildConfig
import dev.yybrowser.images.Downloads
import dev.yybrowser.images.Shots
import dev.yybrowser.web.Address
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Uploads

class MainActivity : ComponentActivity() {
    private var browser: Browser? = null
    private var lock: AppLock? = null
    private var onPicked: ((List<Uri>) -> Unit)? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        onPicked?.invoke(Uploads.picked(this, r.resultCode, r.data))
        onPicked = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 最近使ったアプリの一覧に、見ていたページを出さない
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        val app = application as App
        Grayscale.apply(app.store.settings)
        Grayscale.cover(window.decorView)
        if (!app.supported) {
            setContent { Themed { UpdateNeeded(::openWebViewPage) } }
            return
        }
        val b = Browser(this, app, lifecycleScope)
        browser = b
        b.pickFiles = { intent, done ->
            onPicked?.invoke(emptyList())
            onPicked = done
            runCatching { pickFile.launch(intent) }.onFailure { onPicked = null }.isSuccess
        }
        b.newTab(url = urlOf(intent))
        val downloads = Downloads(b)
        val shots = Shots(b, downloads)
        val l = AppLock(this, b)
        lock = l
        setContent { BarIcons(window); Themed { CompositionLocalProvider(LocalLocked provides b.covered) { Root(b, downloads, shots, l) } } }
        l.engage()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        urlOf(intent)?.let { browser?.newTab(url = it) }
    }

    private fun urlOf(intent: Intent): String? =
        intent.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.takeIf { Address.origin(it) != null }

    override fun onStart() {
        super.onStart()
        browser?.takeIf { !it.covered }?.current?.web?.onResume()
    }

    override fun onResume() {
        super.onResume()
        lock?.resumed = true
    }

    override fun onPause() {
        lock?.resumed = false
        // 一覧から払って閉じられると、onStop の後では書き終わらないことがある
        browser?.keepLogins()
        super.onPause()
    }

    /** ほかのアプリに移り始めた。すぐ戻ると onStop は来ないので、ここでも覆う */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        lock?.engage()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) (application as App).clip.sweep()
    }

    override fun onStop() {
        browser?.current?.web?.onPause()
        browser?.keepLogins()
        super.onStop()
        // 画面が消えたときや、通知などから移ったとき
        if (!isFinishing) lock?.engage()
    }

    override fun onDestroy() {
        lock?.destroy()
        browser?.destroy()
        super.onDestroy()
    }

    private fun openWebViewPage() {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.webview"))) }
    }
}

@androidx.compose.runtime.Composable
internal fun Themed(content: @androidx.compose.runtime.Composable () -> Unit) = MaterialTheme(
    if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFFC9BEFF), secondaryContainer = Color(0xFF3B3552))
    else lightColorScheme(primary = Color(0xFF5B4B9A), secondaryContainer = Color(0xFFE6DEFF)),
) { Surface(Modifier.fillMaxSize(), content = content) }

@androidx.compose.runtime.Composable
private fun UpdateNeeded(open: () -> Unit) = Column(Modifier.safeDrawingPadding().padding(24.dp)) {
    Text("Android System WebView の更新が必要です", style = MaterialTheme.typography.titleLarge)
    Text("今の版には、音を切る機能やプライベートのデータを分ける機能がありません。更新してから開き直してください。", Modifier.padding(vertical = 16.dp))
    Button(open) { Text("Play ストアを開く") }
}
