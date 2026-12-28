package dev.yybrowser.ui

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import dev.yybrowser.web.Browser
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** [OTHER] は、代わりの方法のボタンを押したとき */
enum class Auth { OK, OTHER, CANCELED, FAILED }

/** 指紋・顔・画面ロックのうち [allowed] で本人か確かめる。画面ロックを含めないときは [other]（代わりの方法のボタン）が要る。 */
suspend fun Activity.authenticate(title: String, allowed: Int, other: String? = null): Auth = suspendCancellableCoroutine { k ->
    val signal = CancellationSignal()
    k.invokeOnCancellation { signal.cancel() }
    BiometricPrompt.Builder(this)
        .setTitle(title)
        .setAllowedAuthenticators(allowed)
        .apply { other?.let { setNegativeButton(it, mainExecutor) { _, _ -> if (k.isActive) k.resume(Auth.OTHER) } } }
        .build()
        .authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { if (k.isActive) k.resume(Auth.OK) }
            override fun onAuthenticationError(code: Int, message: CharSequence) {
                val canceled = code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED ||
                    code == BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT
                if (k.isActive) k.resume(if (canceled) Auth.CANCELED else Auth.FAILED)
            }
        })
}

/** 認証情報の保存先を使う。鍵の期限が切れていれば本人の確認をしてやり直す。できなければ null。 */
suspend fun <T : Any> Browser.withVault(title: String, block: () -> T): T? {
    if (!activity.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
        notice("認証情報を保存するには、端末に画面ロックを設定してください")
        return null
    }
    fun Throwable.has(type: Class<*>) = generateSequence(this) { it.cause }.any { type.isInstance(it) }
    repeat(2) {
        try {
            return withContext(Dispatchers.IO) { block() }.also { refreshVault() }
        } catch (e: Exception) {
            when {
                e.has(UserNotAuthenticatedException::class.java) ->
                    if (activity.authenticate(title, Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL) != Auth.OK) return null
                e.has(KeyPermanentlyInvalidatedException::class.java) -> {
                    withContext(Dispatchers.IO) { app.vault.reset() }
                    refreshVault()
                    notice("画面ロックが解除されたため、以前の認証情報は読めなくなりました。バックアップがあれば「認証情報」で復元できます")
                    return null
                }
                else -> {
                    notice("認証情報を扱えません: ${e.message ?: e.javaClass.simpleName}")
                    return null
                }
            }
        }
    }
    return null
}
