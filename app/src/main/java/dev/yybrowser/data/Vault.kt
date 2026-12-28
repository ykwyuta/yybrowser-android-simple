package dev.yybrowser.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 認証なしで読める控え。どのサイトの情報があるかだけを持ち、パスワードは持たない。 */
@Serializable
data class VaultIndex(
    val entries: List<Entry> = emptyList(),
    val never: Set<String> = emptySet(),
    /** 認証情報を変えるたびに増える番号と、最後にバックアップしたときの番号・時刻 */
    val revision: Int = 0,
    val backedUp: Int = 0,
    val backupAt: Long = 0,
) {
    /** [reused] は、ほかのサイトと同じパスワードを使っているか */
    @Serializable
    data class Entry(val origin: String, val user: String, val reused: Boolean = false)

    val needsBackup get() = entries.isNotEmpty() && (backupAt == 0L || backedUp != revision)
}

/** バックアップの中身 */
@Serializable
data class Backup(val credentials: List<Credential>, val never: Set<String> = emptySet(), val createdAt: Long = 0)

/**
 * サイトの認証情報の保存先。
 *
 * 本体は、端末の認証（指紋・顔・画面ロック）をしてから 60 秒だけ使える Android Keystore の鍵で
 * 暗号化する。鍵は安全な領域の外に出ないので、このアプリ自身も認証なしには読めない。
 */
class Vault(context: Context) {
    private val secrets = SealedFile(File(context.filesDir, "vault.bin"), "yybrowser.vault", auth = true)
    private val indexFile = SealedFile(File(context.filesDir, "vault-index.bin"), "yybrowser.vault-index", auth = false)

    val index: VaultIndex
        @Synchronized get() = runCatching { indexFile.read()?.let { json.decodeFromString<VaultIndex>(it) } }.getOrNull() ?: VaultIndex()

    /** 認証していないと `UserNotAuthenticatedException` */
    @Synchronized
    fun all(): List<Credential> {
        val list = secrets.read()?.let { json.decodeFromString<List<Credential>>(it) }.orEmpty()
        // 以前の版の控えや、書いている途中で落ちたときの控えを直す
        val i = index
        val entries = Credentials.index(list)
        if (i.entries != entries) writeIndex(i.copy(entries = entries))
        return list
    }

    /** ログインで使ったものを入れる。同じサイト・同じ名前があれば置き換え、前のパスワードを残す。 */
    @Synchronized
    fun put(c: Credential) = write(Credentials.put(all(), c))

    /** [old] を [new] にする（[old] がなければ加える）。同じサイト・同じ名前がほかにあれば何もせず false */
    @Synchronized
    fun edit(old: Credential?, new: Credential): Boolean {
        val next = Credentials.edit(all(), old, new) ?: return false
        write(next)
        return true
    }

    @Synchronized
    fun merge(from: Backup, replace: Boolean) {
        write(Credentials.merge(all(), from.credentials, replace))
        if (from.never.isNotEmpty()) writeIndex(index.run { copy(never = never + from.never) })
    }

    /** バックアップに入れる中身と、その番号 */
    @Synchronized
    fun snapshot(): Pair<Backup, Int> = all().let { Backup(it, index.never, System.currentTimeMillis()) to index.revision }

    @Synchronized
    fun markBackedUp(revision: Int) = writeIndex(index.copy(backedUp = revision, backupAt = System.currentTimeMillis()))

    @Synchronized
    fun remove(origin: String, user: String) = write(all().filterNot { it.origin == origin && it.user == user })

    @Synchronized
    fun never(origin: String) = writeIndex(index.copy(never = index.never + origin))

    /** 画面ロックを外すと鍵は失われ、中身は二度と読めない。読めなくなったものを片付けて使い直せるようにする。 */
    @Synchronized
    fun reset() {
        secrets.reset()
        writeIndex(index.run { copy(entries = emptyList(), revision = revision + 1) })
    }

    private fun write(list: List<Credential>) {
        // 途中で落ちても「バックアップ済み」と誤って見せないよう、番号を先に進める
        writeIndex(index.run { copy(revision = revision + 1) })
        secrets.write(json.encodeToString(list))
        writeIndex(index.copy(entries = Credentials.index(list)))
    }

    private fun writeIndex(i: VaultIndex) = indexFile.write(json.encodeToString(i))

    companion object {
        val json = Json { ignoreUnknownKeys = true }
        const val AUTH_SECONDS = 60
    }
}

/** Android Keystore の鍵（AES-256-GCM）で暗号化したファイル。 */
internal class SealedFile(private val file: File, private val alias: String, private val auth: Boolean) {
    private val atomic = AtomicFile(file)

    fun read(): String? {
        if (!file.exists()) return null
        // 暗号文があるのに鍵がないときは、作り直しても読めない
        val key = existing() ?: throw KeyPermanentlyInvalidatedException()
        val b = atomic.readFully()
        val n = b[0].toInt()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 1, n))
        return cipher.doFinal(b, 1 + n, b.size - 1 - n).decodeToString()
    }

    fun write(text: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existing() ?: create())
        val body = cipher.doFinal(text.toByteArray())
        atomic.replace(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + body)
    }

    fun reset() {
        KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias)
        atomic.delete()
    }

    private fun existing() = KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as? SecretKey

    private fun create(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (auth) {
            spec.setUserAuthenticationRequired(true).setUserAuthenticationParameters(
                Vault.AUTH_SECONDS, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec.build()) }.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
