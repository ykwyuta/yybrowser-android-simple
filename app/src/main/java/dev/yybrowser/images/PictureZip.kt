package dev.yybrowser.images

import dev.yybrowser.data.Sites
import dev.yybrowser.net.readAtMost
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** 画像として保存できるものではなかった。元のファイルのままなら保存できる */
class NotPictures(message: String) : IOException(message)

/** 画像だけが入った zip。 */
class PictureZip(file: File) : Closeable {
    // 名前の文字コードは書かれていないことが多いので、バイトのまま受け取って後で決める
    private val zip = try {
        ZipFile(file, Charsets.ISO_8859_1)
    } catch (e: ZipException) {
        throw NotPictures("zip を開けません（パスワード付きか、壊れています）")
    }

    /** 画像。zip に入っている順 */
    val entries: List<ZipEntry> = zip.entries().asSequence().filterNot { it.isDirectory || ignored(nameOf(it)) }.toList()

    /** すべてが画像であることを、中身で確かめる。 */
    fun check() {
        if (entries.isEmpty()) throw NotPictures("zip に画像が入っていません")
        val other = entries.firstOrNull { e ->
            val head = try {
                zip.getInputStream(e).use { it.head() }
            } catch (x: ZipException) {
                throw NotPictures("zip の中身を読めません（パスワード付きか、壊れています）")
            }
            Picture.sniff(head) == null
        } ?: return
        throw NotPictures("zip に画像以外が入っています: ${nameOf(other)}")
    }

    fun read(entry: ZipEntry): Picture {
        val bytes = zip.getInputStream(entry).use { it.readAtMost(Picture.MAX_BYTES) }
        // ZipFile は照合しない
        if (entry.crc != -1L && CRC32().apply { update(bytes) }.value != entry.crc) throw IOException("壊れています")
        // フォルダは除き、ファイル名に使えない文字を置き換える
        return Picture.named(nameOf(entry).substringAfterLast('/').substringAfterLast('\\').map { if (it in Sites.UNSAFE || it.isISOControl()) '_' else it }.joinToString("").ifBlank { "image" }, bytes)
    }

    override fun close() = zip.close()

    companion object {
        private val JUNK = setOf("thumbs.db", "desktop.ini", ".ds_store")

        /** zip らしいか（中身を見る前の見当） */
        fun likely(name: String, type: String?): Boolean {
            val mime = type.orEmpty().substringBefore(';').trim().lowercase()
            return mime in setOf("application/zip", "application/x-zip-compressed", "application/x-zip") || name.endsWith(".zip", ignoreCase = true)
        }

        fun matches(head: ByteArray) = head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
            (head[2].toInt() == 3 && head[3].toInt() == 4 || head[2].toInt() == 5 && head[3].toInt() == 6)

        /** 同じ zip を取り直したときに、保存済みのものを見分ける */
        fun key(entry: ZipEntry) = "${entry.name}|${entry.size}|${entry.crc}"

        /** OS が勝手に入れるファイル */
        private fun ignored(name: String) = name.startsWith("__MACOSX/") || name.substringAfterLast('/').let { it.lowercase() in JUNK || it.startsWith("._") }

        /** UTF-8 でなければ、日本語の Windows で作られたものとみなす */
        fun nameOf(entry: ZipEntry): String {
            val raw = entry.name
            // 1 バイトに収まらない文字があれば、UTF-8 と明記されていて、もう読めている
            if (raw.any { it.code > 0xff }) return raw
            val bytes = raw.toByteArray(Charsets.ISO_8859_1)
            return try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                String(bytes, Charset.forName("windows-31j"))
            }
        }
    }
}

/** 形式を見分けるための先頭。 */
fun InputStream.head(): ByteArray {
    val buf = ByteArray(16)
    var n = 0
    while (n < buf.size) {
        val r = read(buf, n, buf.size - n)
        if (r < 0) break
        n += r
    }
    return buf.copyOf(n)
}
