package dev.yybrowser

import android.app.Application
import android.webkit.WebSettings
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.webkit.WebViewFeature
import dev.yybrowser.data.LockCode
import dev.yybrowser.data.Store
import dev.yybrowser.data.Vault
import dev.yybrowser.net.Http
import dev.yybrowser.ui.Clip
import dev.yybrowser.web.Ads
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Gateway
import dev.yybrowser.web.Uploads
import dev.yybrowser.web.UserAgent
import java.io.File

class App : Application() {
    init {
        // アドレスバーやアプリの入力欄を自動入力サービスに渡さない。
        // 渡すと、同じ画面にある WebView の欄のほうが捨てられてしまう（ViewGroup.dispatchProvideAutofillStructure）
        @OptIn(ExperimentalComposeUiApi::class)
        ComposeUiFlags.isSemanticAutofillEnabled = false
    }

    val store by lazy { Store(this) }
    val vault by lazy { Vault(this) }
    val lockCode by lazy { LockCode(store) }
    val clip by lazy { Clip(this) }
    val gateway by lazy { Gateway(this) }
    val ads by lazy { Ads(File(filesDir, "filters"), store) }

    /** 音を切る・プライベートの分離などに要る機能がそろっているか。欠けていれば使わせない */
    val supported by lazy {
        listOf(
            WebViewFeature.MUTE_AUDIO, WebViewFeature.MULTI_PROFILE,
            WebViewFeature.DOCUMENT_START_SCRIPT, WebViewFeature.WEB_MESSAGE_LISTENER,
        ).all { WebViewFeature.isFeatureSupported(it) }
    }

    /** 起動した最初の 1 度だけ呼ぶ。 */
    val chromeVersion by lazy {
        val v = Regex("Chrome/(\\d+)").find(WebSettings.getDefaultUserAgent(this))?.groupValues?.get(1) ?: "140"
        Http.userAgent = UserAgent.string(v, desktop = false)
        // 前回の終わり方によらず、残っているプライベートのデータを消す
        Browser.sweep(store)
        Uploads.sweep(this)
        gateway.start()
        ads.start()
        v
    }
}
