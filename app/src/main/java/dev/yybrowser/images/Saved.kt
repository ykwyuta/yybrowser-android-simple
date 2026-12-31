package dev.yybrowser.images

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import dev.yybrowser.net.readAtMost
import java.io.IOException

/** このアプリがそのままギャラリーに保存した画像。[dir] は「yybrowser」の中のフォルダ（なければ空）。 */
data class Saved(val uri: Uri, val name: String, val dir: String) {
    fun read(context: Context): Picture = Picture.named(
        name, (context.contentResolver.openInputStream(uri) ?: throw IOException("開けません")).use { it.readAtMost(Picture.MAX_BYTES) },
    )

    companion object {
        private val BASE = Environment.DIRECTORY_PICTURES + "/yybrowser"

        /** 新しい順。権限を求めないので、Android はこのアプリが作ったものだけを返す。 */
        fun list(context: Context): List<Saved> {
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
            return context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("$BASE/%"), "${MediaStore.MediaColumns._ID} DESC",
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        Saved(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getString(1).orEmpty(), dirOf(c.getString(2).orEmpty())),
                    )
                }
            }.orEmpty()
        }

        fun dirOf(path: String) = path.trim('/').split('/').drop(2).joinToString("/")
    }
}
