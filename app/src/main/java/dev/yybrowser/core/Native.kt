package dev.yybrowser.core

/** Rust 側（`rust/src/bridge.rs`）の関数。失敗すると [NativeException] を投げる。 */
object Native {
    init {
        System.loadLibrary("yybrowser")
    }

    /** キャッシュにあるリスト（URL を改行で区切る）からエンジンを作り直し、規則の数を返す */
    external fun adsBuild(dir: String, urls: String): Int
    external fun adsDue(dir: String, url: String): Boolean

    /** ダウンロードしたものを確かめて保存する。フィルタリストでなければ例外 */
    external fun adsStore(dir: String, url: String, body: ByteArray): Boolean
    external fun adsFail(dir: String, url: String, error: String): Boolean

    /** `{"fetched":秒,"rules":数,"error":"…"}` */
    external fun adsState(dir: String, url: String): String

    /** kinds は adblock の種類の名前（`|` で区切って複数渡せる） */
    external fun shouldBlock(url: String, page: String, kinds: String): Boolean
    external fun hostCss(page: String): String
    external fun genericCss(page: String, tokens: String): String

    /** 認証情報のバックアップを、専用のパスワードで暗号化する（1 秒ほどかかることがある） */
    external fun sealBackup(password: String, data: ByteArray): ByteArray
    external fun openBackup(password: String, file: ByteArray): ByteArray
}

class NativeException(message: String) : RuntimeException(message)
