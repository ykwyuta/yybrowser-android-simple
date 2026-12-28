package dev.yybrowser.web

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient.FileChooserParams
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID

/** ページに渡すファイル（アップロード）。選ぶ画面の開き方と、選んだものの受け取り方。 */
object Uploads {
    /** これより大きく、そのまま読めるファイルは写しを作らない */
    private const val COPY_LIMIT = 200L shl 20

    private fun types(params: FileChooserParams): List<String> {
        val map = MimeTypeMap.getSingleton()
        return mimeTypes(params.acceptTypes.toList()) { map.getMimeTypeFromExtension(it) }
    }

    fun intent(params: FileChooserParams): Intent {
        val types = types(params)
        return Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(commonType(types)).apply {
            if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
    }

    /** accept 属性の値を MIME の型にする。分からないものが混じれば、絞らない（空を返す）。 */
    fun mimeTypes(accept: List<String>, byExtension: (String) -> String?): List<String> {
        val items = accept.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val types = items.map { if (it.startsWith(".")) byExtension(it.drop(1)) else it.takeIf { t -> '/' in t } }
        return if (null in types) emptyList() else types.filterNotNull().distinct()
    }

    /** すべてを含む 1 つの型 */
    fun commonType(types: List<String>): String {
        types.singleOrNull()?.let { return it }
        val group = types.map { it.substringBefore('/') }.distinct().singleOrNull() ?: return "*/*"
        return "$group/*"
    }

    /**
     * 選ばれたもの。複数を選べる欄では、写真の選択画面は 1 枚でも clipData のほうに入れて返す
     * （FileChooserParams.parseResult は data しか見ない）。
     */
    fun picked(context: Context, resultCode: Int, data: Intent?): List<Uri> {
        if (resultCode != Activity.RESULT_OK || data == null) return emptyList()
        val clip = data.clipData
        val all = if (clip != null && clip.itemCount > 0) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        // ほかのアプリが、このアプリの中のファイルを指して送らせることを防ぐ
        return all.filter { it.scheme == ContentResolver.SCHEME_CONTENT && it.authority?.startsWith(context.packageName) != true }.distinct()
    }

    private fun root(context: Context) = File(context.cacheDir, "uploads")

    fun folder(context: Context) = File(root(context), UUID.randomUUID().toString())

    /** 前回の終わり方によらず、残っている写しを消す。 */
    fun sweep(context: Context) {
        root(context).deleteRecursively()
    }

    /**
     * ページが読める形にする。クラウドの写真は、大きさが分からず 1 度しか読めない流れとして届き、
     * WebView はそれを送れないので、[folder] に写してから渡す。時間がかかることがある。
     */
    fun prepare(context: Context, uri: Uri, folder: File): Uri {
        val resolver = context.contentResolver
        var name = ""
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).let { if (it >= 0) name = c.getString(it).orEmpty() }
                c.getColumnIndex(OpenableColumns.SIZE).let { if (it >= 0 && !c.isNull(it)) size = c.getLong(it) }
            }
        }
        val fd = resolver.openFileDescriptor(uri, "r") ?: throw IOException("ファイルを開けません")
        fd.use {
            if (size > COPY_LIMIT && it.statSize == size) return uri
            val out = place(folder, name, resolver.getType(uri))
            // fd は外側の use が閉じる（閉じる前でないと checkError が効かない）
            val from = FileInputStream(it.fileDescriptor)
            out.outputStream().use { to -> from.copyTo(to) }
            // 流れの途中で相手が失敗したとき、欠けたものを送らない
            if (it.canDetectErrors()) it.checkError()
            if (out.length() == 0L && size != 0L) throw IOException("中身を受け取れませんでした")
            return share(context, out)
        }
    }

    /** 同じ名前のものを選んでもぶつからないよう、1 つずつ別のフォルダに置く。 */
    private fun place(folder: File, name: String, type: String?): File {
        val dir = File(folder, UUID.randomUUID().toString()).apply { mkdirs() }
        return File(dir, fileName(name, MimeTypeMap.getSingleton().getExtensionFromMimeType(type)))
    }

    private fun share(context: Context, file: File) = FileProvider.getUriForFile(context, context.packageName + ".uploads", file)

    /** ページに見せる名前。拡張子がなければ [extension] を付ける（ページは名前で種類を見分ける）。 */
    fun fileName(name: String, extension: String?): String {
        val clean = name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").trim().trimStart('.').takeLast(80).ifEmpty { "file" }
        return if (clean.substringAfterLast('.', "").isEmpty() && extension != null) "${clean.trimEnd('.')}.$extension" else clean
    }
}
