package dev.yybrowser.web

import java.net.URLEncoder

/** アドレスバーに入れた文字を、開く URL にする。 */
object Address {
    private val HOST = Regex("""^(localhost|\d{1,3}(\.\d{1,3}){3}|([\p{L}\p{N}]([\p{L}\p{N}_-]*[\p{L}\p{N}])?\.)+\p{L}[\p{L}\p{N}-]*[\p{L}\p{N}])(:\d{1,5})?([/?#].*)?$""")
    private val LOCAL = Regex("""^(localhost|\d{1,3}(\.\d{1,3}){3})([:/?#].*)?$""")

    fun resolve(input: String, safeSearch: Boolean): String {
        val t = input.trim()
        return when {
            t.startsWith("http://", true) || t.startsWith("https://", true) || t == "about:blank" -> t
            // 家の中の機器は https を持たないことが多い
            LOCAL.matches(t) && HOST.matches(t) -> "http://$t"
            HOST.matches(t) -> "https://$t"
            else -> search(t, safeSearch)
        }
    }

    /** DuckDuckGo。kp はセーフサーチ（1 = 強、-2 = 切） */
    fun search(words: String, safeSearch: Boolean) =
        "https://duckduckgo.com/?q=${URLEncoder.encode(words, "UTF-8")}&kp=${if (safeSearch) "1" else "-2"}"

    /** 保存した認証情報と照らす出所（`https://example.com:8443`）。Web のページでなければ null。 */
    fun origin(url: String): String? {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase() ?: return null
        val host = u.host?.lowercase() ?: return null
        val port = when {
            u.port < 0 || (scheme == "https" && u.port == 443) || (scheme == "http" && u.port == 80) -> ""
            else -> ":${u.port}"
        }
        return if (scheme == "https" || scheme == "http") "$scheme://$host$port" else null
    }
}
