package dev.yybrowser.ui

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import dev.yybrowser.R
import dev.yybrowser.data.LockCode
import dev.yybrowser.web.Browser
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** ロック中か。ロック中に出てきたダイアログは、ロックの画面の上に重ならないよう、開くまで待たせる */
val LocalLocked = compositionLocalOf { false }

/**
 * アプリ全体のロック。指紋か顔、どちらもだめなら 8 桁のコードで開く。
 *
 * 開いているダイアログや全画面の動画も隠せるよう、別のウィンドウで覆う。離れるときに覆っておくので、
 * 戻ってきたときに中身が一瞬見えることもない。
 */
class AppLock(private val activity: ComponentActivity, private val browser: Browser) {
    private enum class Step { ASK, CODE, SETUP }

    private val code = browser.app.lockCode
    private var step by mutableStateOf(Step.ASK)
    private var message by mutableStateOf<String?>(null)
    /** 覆うたびに増える番号。前の入力を残さず、確認も 1 度ずつ自動で出す */
    private var round by mutableIntStateOf(0)
    /** アプリが前にあるか。離れていく途中に確認を出さない */
    var resumed by mutableStateOf(false)
    private var changing = false
    private var dialog: ComponentDialog? = null
    private var asking: Job? = null

    fun engage() {
        asking?.cancel()
        changing = false
        step = Step.ASK
        message = null
        round++
        browser.cover(true)
        if (dialog == null) dialog = window().apply { show() }
    }

    /** 本人か確かめてから、コードを決め直す。 */
    fun changeCode() {
        engage()
        changing = true
    }

    fun destroy() {
        asking?.cancel()
        dialog?.dismiss()
        dialog = null
    }

    private fun open() {
        destroy()
        browser.cover(false)
    }

    private fun passed() {
        if (changing || !code.exists) { message = null; step = Step.SETUP } else open()
    }

    private fun ask() {
        asking?.cancel()
        asking = activity.lifecycleScope.launch {
            message = null
            if (!code.exists) {
                // 初めてのとき。拾った人が勝手にコードを決められないよう、端末の持ち主か確かめる
                if (!activity.getSystemService(KeyguardManager::class.java).isDeviceSecure) return@launch passed()
                when (activity.authenticate("yybrowser のロックを設定", Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)) {
                    Auth.OK -> passed()
                    else -> message = "確認できませんでした"
                }
                return@launch
            }
            if (!biometrics()) {
                step = Step.CODE
                message = "指紋・顔が使えません。8 桁のコードを入れてください"
                return@launch
            }
            when (activity.authenticate("yybrowser を開く", Authenticators.BIOMETRIC_WEAK, "8 桁のコードを使う")) {
                Auth.OK -> passed()
                Auth.OTHER -> step = Step.CODE
                Auth.CANCELED -> {}
                Auth.FAILED -> { step = Step.CODE; message = "指紋・顔で確認できません。8 桁のコードを入れてください" }
            }
        }
    }

    private fun biometrics() = activity.getSystemService(BiometricManager::class.java)
        .canAuthenticate(Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS

    private fun window() = ComponentDialog(activity, R.style.Theme_YyBrowser).apply {
        setCancelable(false)
        onBackPressedDispatcher.addCallback { activity.moveTaskToBack(true) }
        window?.let {
            it.setWindowAnimations(0)
            WindowCompat.setDecorFitsSystemWindows(it, false)
            Grayscale.cover(it.decorView)
        }
        setContentView(ComposeView(activity).apply {
            setContent {
                val dark = isSystemInDarkTheme()
                LaunchedEffect(dark) {
                    window?.let { w ->
                        WindowCompat.getInsetsController(w, w.decorView).run {
                            isAppearanceLightStatusBars = !dark
                            isAppearanceLightNavigationBars = !dark
                        }
                    }
                }
                Themed { key(round) { LockScreen() } }
            }
        })
    }

    @Composable
    private fun LockScreen() {
        // 端末のロックを外している途中などに出すと失敗するので、画面が前に来てから出す
        var asked by remember { mutableStateOf(false) }
        val focused = LocalWindowInfo.current.isWindowFocused
        val ready = focused && resumed
        LaunchedEffect(ready) { if (ready && !asked) { asked = true; ask() } }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (step) {
                Step.ASK -> {
                    Text("ロックしています", style = MaterialTheme.typography.titleLarge)
                    Message()
                    Button(::ask) { Text(if (code.exists) "指紋・顔で開く" else "本人の確認をして始める") }
                    if (code.exists) TextButton({ asking?.cancel(); message = null; step = Step.CODE }) { Text("8 桁のコードを使う") }
                }
                Step.CODE -> EnterCode()
                Step.SETUP -> SetCode()
            }
        }
    }

    @Composable
    private fun Message() = message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    @Composable
    private fun EnterCode() {
        var value by remember { mutableStateOf("") }
        Text("8 桁のコード", style = MaterialTheme.typography.titleLarge)
        PinField(value, LockCode.DIGITS, "8 桁の数字") { value = it }
        Message()
        Button({
            message = code.check(value)
            value = ""
            if (message == null) passed()
        }, Modifier.fillMaxWidth(), enabled = LockCode.valid(value)) { Text("開く") }
        if (remember { biometrics() }) TextButton({ step = Step.ASK; ask() }) { Text("指紋・顔で開く") }
    }

    @Composable
    private fun SetCode() {
        var value by remember { mutableStateOf("") }
        var again by remember { mutableStateOf("") }
        Text("8 桁のコードを決める", style = MaterialTheme.typography.titleLarge)
        Text("指紋でも顔でも開けないときに使います。忘れると、指紋・顔が使えない間は開けません。端末の画面ロックとは別の番号にしてください。")
        PinField(value, LockCode.DIGITS, "8 桁の数字") { value = it }
        PinField(again, LockCode.DIGITS, "もう一度") { again = it }
        Message()
        Button({
            message = when {
                value != again -> "2 つの番号が違います"
                LockCode.weak(value) -> "推測されやすい番号です。別の番号にしてください"
                else -> runCatching { code.set(value) }.exceptionOrNull()?.let { "保存できません: ${it.message}" }
            }
            if (message == null) open()
        }, Modifier.fillMaxWidth(), enabled = LockCode.valid(value) && LockCode.valid(again)) { Text("決める") }
        if (changing) TextButton(::open) { Text("変えずに戻る") }
    }
}
