package dev.yybrowser.data

import kotlinx.serialization.Serializable

/** セッショングループ。Cookie・保存データの置き場所を [id] ごとに分け、同じサイトに別のアカウントでログインできるようにする。 */
@Serializable
data class SessionGroup(val id: String, val name: String)

object Groups {
    const val MAX_NAME = 30

    /** 付けられない名前なら、その理由。[self] は名前を変えるグループ */
    fun problem(name: String, groups: List<SessionGroup>, self: String? = null): String? = when {
        name.trim().length > MAX_NAME -> "$MAX_NAME 文字までにしてください"
        groups.any { it.id != self && it.name == name.trim() } -> "同じ名前のグループがあります"
        else -> null
    }
}
