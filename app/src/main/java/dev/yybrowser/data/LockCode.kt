package dev.yybrowser.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * アプリを開く 8 桁のコード。
 *
 * 端末の外に出せない Keystore の鍵で作った値だけを残すので、設定のファイルを手に入れても総当たりはできない。
 */
class LockCode(private val store: Store) {
    val exists get() = store.settings.lockCode.isNotEmpty()

    fun set(value: String) {
        check(valid(value))
        val key = existing() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
            .apply { init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build()) }.generateKey()
        val made = tag(key, value)
        store.update { it.copy(lockCode = made, lockFailures = 0) }
    }

    /** 違っていれば理由を返す。5 回続けて間違えると、待ち時間が倍々に延びる。 */
    fun check(value: String, now: Long = System.currentTimeMillis()): String? {
        val s = store.settings
        val left = waitSeconds(s.lockFailures, s.lockFailedAt, now)
        if (left > 0) return "間違いが続いたため、あと $left 秒待ってください"
        // 確かめる前に数え、途中で終わらせて数を逃れることを防ぐ
        store.update { it.copy(lockFailures = it.lockFailures + 1, lockFailedAt = now) }
        val made = runCatching { existing()?.let { tag(it, value) } }.getOrNull() ?: return "コードを確かめられません。指紋・顔で開いてください"
        if (!MessageDigest.isEqual(made.toByteArray(), s.lockCode.toByteArray())) return "コードが違います"
        store.update { it.copy(lockFailures = 0) }
        return null
    }

    @OptIn(ExperimentalStdlibApi::class)
    private fun tag(key: SecretKey, value: String) =
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(value.toByteArray()).toHexString()

    private fun existing() = KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    companion object {
        const val DIGITS = 8
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "yybrowser.lock"

        fun valid(value: String) = value.length == DIGITS && value.all { it in '0'..'9' }

        fun waitSeconds(failures: Int, failedAt: Long, now: Long): Long {
            if (failures < 5) return 0
            val wait = (30L shl (failures - 5).coerceAtMost(5)).coerceAtMost(900) * 1000
            // 時計を戻しても待ち時間より長くは待たせない
            return ((failedAt + wait - now).coerceIn(0, wait) + 999) / 1000
        }

        /** 同じ数字だけのものと、12345678 のような並び */
        fun weak(value: String) = value.zipWithNext { a, b -> b - a }.toSet().let { it.size == 1 && it.first() in -1..1 }
    }
}
