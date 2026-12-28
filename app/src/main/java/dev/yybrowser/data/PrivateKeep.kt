package dev.yybrowser.data

/** プライベートのタブを閉じた後も、ログインの状態（Cookie と保存データ）を残す期間。最後に使ったときから数える。 */
enum class PrivateKeep(val label: String, private val days: Int) {
    NONE("残さない（閉じたらすぐ消す）", 0),
    DAY("1 日", 1),
    WEEK("7 日", 7),
    MONTH("30 日", 30);

    /** [usedAt] に最後に使ったものを、[now] にまだ残しておくか */
    fun holds(usedAt: Long, now: Long = System.currentTimeMillis()) = now - usedAt < days * 86_400_000L
}
