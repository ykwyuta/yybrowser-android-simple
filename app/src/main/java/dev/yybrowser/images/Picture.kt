package dev.yybrowser.images

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.URLUtil
import java.io.IOException
import java.io.OutputStream

/** 保存する画像（元のファイルのまま）。 */
class Picture(val name: String, val mime: String, val bytes: ByteArray) {
    companion object {
        const val MAX_BYTES = 100 * 1024 * 1024

        /** 中身から形式を決め、名前の拡張子を合わせる。画像でなければ例外。 */
        fun of(bytes: ByteArray, url: String, disposition: String?, type: String?): Picture {
            return named(if (url.startsWith("http")) URLUtil.guessFileName(url, disposition, type) else "image", bytes)
        }

        fun named(name: String, bytes: ByteArray): Picture {
            val mime = sniff(bytes) ?: throw NotPictures("対応していない画像の形式です")
            return Picture(withExtension(name, mime), mime, bytes)
        }

        /** 保存できる画像らしいか（中身を見る前の見当） */
        fun likely(name: String, type: String?): Boolean {
            val mime = type.orEmpty().substringBefore(';').trim().lowercase()
            return mime in EXTENSIONS || mime == "image/jpg" ||
                ((mime.isEmpty() || mime.endsWith("octet-stream")) && EXTENSIONS.values.any { name.substringAfterLast('.', "").lowercase() in it })
        }

        /** サーバーが種類を伝えず、名前からも分からないもの。保存するときに中身で決める */
        fun unknown(name: String, type: String?): Boolean {
            val mime = type.orEmpty().substringBefore(';').trim().lowercase()
            return (mime.isEmpty() || mime.endsWith("octet-stream")) && name.substringAfterLast('.', "").lowercase() in setOf("", "bin")
        }

        fun withExtension(name: String, mime: String): String {
            val ext = EXTENSIONS.getValue(mime)
            val dot = name.lastIndexOf('.')
            val current = if (dot > 0) name.substring(dot + 1).lowercase() else ""
            if (ext.contains(current)) return name
            val known = current == "bin" || EXTENSIONS.values.any { current in it }
            return (if (known) name.substring(0, dot) else name) + "." + ext.first()
        }

        fun sniff(b: ByteArray): String? {
            fun at(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it] == s[it].code.toByte() }
            return when {
                at(0, "\u00ff\u00d8\u00ff") -> "image/jpeg"
                at(0, "\u0089PNG") -> "image/png"
                at(0, "GIF8") -> "image/gif"
                at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
                at(4, "ftypavif") || at(4, "ftypavis") -> "image/avif"
                at(4, "ftyphei") || at(4, "ftypmif1") -> "image/heif"
                at(0, "BM") -> "image/bmp"
                else -> null
            }
        }

        private val EXTENSIONS = mapOf(
            "image/jpeg" to listOf("jpg", "jpeg"),
            "image/png" to listOf("png"),
            "image/gif" to listOf("gif"),
            "image/webp" to listOf("webp"),
            "image/avif" to listOf("avif"),
            "image/heif" to listOf("heic", "heif"),
            "image/bmp" to listOf("bmp"),
        )
    }
}

/** 共有の場所（ギャラリーやダウンロード）に書く。[dir] があれば、その中のフォルダに入れる。途中で失敗したら残さない。 */
fun saveShared(context: Context, image: Boolean, name: String, mime: String, dir: String = "", write: (OutputStream) -> Unit): Uri {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        val base = if (image) Environment.DIRECTORY_PICTURES + "/yybrowser" else Environment.DIRECTORY_DOWNLOADS
        put(MediaStore.MediaColumns.RELATIVE_PATH, if (dir.isEmpty()) base else "$base/$dir")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val collection = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val uri = resolver.insert(collection, values) ?: throw IOException("保存先を作れません")
    try {
        (resolver.openOutputStream(uri) ?: throw IOException("保存先に書けません")).use(write)
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Throwable) {
        resolver.delete(uri, null, null)
        throw e
    }
}
