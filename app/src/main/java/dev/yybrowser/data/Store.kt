package dev.yybrowser.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class FilterList(val name: String, val url: String, val enabled: Boolean = true)

@Serializable
data class Bookmark(val title: String, val url: String)

@Serializable
data class Settings(
    val privateByDefault: Boolean = true,
    val privateKeep: PrivateKeep = PrivateKeep.WEEK,
    /** 残しているプライベートのプロファイルの名前（なければ空）と、最後に使ったとき */
    val privateProfile: String = "",
    val privateUsedAt: Long = 0,
    val sound: Boolean = false,
    /** 画面から色を抜く */
    val grayscale: Boolean = false,
    /** 色を抜いた画面の、白と黒を入れ替える */
    val grayscaleInvert: Boolean = false,
    val adblock: Boolean = true,
    /** 広告を止めないサイト（ホスト名。サブドメインも含む） */
    val adAllow: Set<String> = emptySet(),
    val lists: List<FilterList> = DEFAULT_LISTS,
    val safeSearch: Boolean = false,
    /** 端末の自動入力（Google パスワードマネージャーなど）に、ログインの欄を渡す */
    val systemAutofill: Boolean = true,
    /** サイトごとの、端末のフォルダの名前（見ているページのドメイン。サブドメインも含む） */
    val sites: Map<String, String> = emptyMap(),
    val bookmarks: List<Bookmark> = emptyList(),
    val groups: List<SessionGroup> = emptyList(),
    /** 削除したグループの id。使ったプロファイルは起動中には消せないので、次の起動で消す */
    val goneGroups: Set<String> = emptySet(),
    /** アプリを開く 8 桁のコードを確かめるための値（[LockCode]） */
    val lockCode: String = "",
    val lockFailures: Int = 0,
    val lockFailedAt: Long = 0,
    val shot: ShotRule = ShotRule(),
    val network: Network = Network(),
) {
    fun site(host: String) = Sites.find(host, sites)
}

/** yyeditor の yybrowser と同じ既定のリスト。同梱はせず、端末がダウンロードする。 */
val DEFAULT_LISTS = listOf(
    FilterList("EasyList", "https://easylist.to/easylist/easylist.txt"),
    FilterList("EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt"),
    FilterList("AdGuard 日本語フィルタ", "https://filters.adtidy.org/extension/ublock/filters/7.txt"),
    FilterList("uBlock filters", "https://ublockorigin.github.io/uAssets/filters/filters.txt", false),
    FilterList("EasyList Cookie List", "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt", false),
)

/** 設定とブックマーク。変更は [update] で行い、すぐファイルに書く。 */
class Store(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "settings.json"))
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    var settings by mutableStateOf(load())
        private set

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(settings)
        if (next == settings) return
        settings = next
        file.replace(json.encodeToString(next).toByteArray())
    }

    private fun load(): Settings {
        if (!file.baseFile.exists()) return Settings()
        return try {
            json.decodeFromString(file.readFully().decodeToString())
        } catch (e: Exception) {
            Log.e("yybrowser", "設定を読めません", e)
            file.baseFile.renameTo(File(file.baseFile.path + ".unreadable"))
            Settings()
        }
    }
}

/** 途中で落ちても壊れないように置き換える。 */
internal fun AtomicFile.replace(bytes: ByteArray) {
    val out = startWrite()
    try {
        out.write(bytes)
        finishWrite(out)
    } catch (e: Exception) {
        failWrite(out)
        throw e
    }
}
