package dev.yybrowser.web

/** タブの Cookie・保存データの置き場所。同じ [Space] のタブどうしだけが、ログインの状態を共有する。 */
sealed interface Space {
    /** タブをすべて閉じるか、アプリを終えると消える */
    data object Private : Space
    data object Normal : Space
    /** 利用者が作ったセッショングループ（[dev.yybrowser.data.SessionGroup]） */
    data class Group(val id: String) : Space
}
