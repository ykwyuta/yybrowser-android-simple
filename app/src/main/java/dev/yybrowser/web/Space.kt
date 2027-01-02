package dev.yybrowser.web

/** タブの Cookie・保存データの置き場所。同じ [Space] のタブどうしだけが、ログインの状態を共有する。 */
sealed interface Space {
    /** 設定に書くときや、中継に伝えるときの名前 */
    val key: String get() = when (this) {
        Private -> "private"
        Normal -> "normal"
        is Group -> "group-$id"
    }

    /** 既定。使わなくなってから、設定した期間（[dev.yybrowser.data.PrivateKeep]）が過ぎると消える */
    data object Private : Space
    data object Normal : Space
    /** 利用者が作ったセッショングループ（[dev.yybrowser.data.SessionGroup]） */
    data class Group(val id: String) : Space

    companion object {
        /** はじめからあるもの */
        val FIXED: List<Space> get() = listOf(Private, Normal)
    }
}
