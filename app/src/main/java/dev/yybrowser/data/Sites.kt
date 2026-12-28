package dev.yybrowser.data

import java.net.IDN

object Sites {
    private val HOST = Regex("[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?(\\.[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?)*")

    /** 入力（URL でもよい）をサイトの名前にする: `https://www.Example.com/a` → `example.com`。名前でなければ null */
    fun clean(input: String): String? {
        val host = input.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':')
        val ascii = runCatching { IDN.toASCII(host.trimEnd('.')) }.getOrNull()?.lowercase()?.removePrefix("www.") ?: return null
        // 「com」のような末尾だけの名前は、関係のないサイトまで含むので受け付けない
        return ascii.takeIf { HOST.matches(it) && ('.' in it || it == "localhost") }
    }

    /** [host] に当てはまる設定。サブドメインも含み、より細かいものを優先する */
    fun find(host: String, all: Map<String, String>): Map.Entry<String, String>? =
        all.entries.filter { host == it.key || host.endsWith("." + it.key) }.maxByOrNull { it.key.length }

    const val UNSAFE = "\\/:*?\"<>|"

    /** フォルダの名前に使えない文字を除く */
    fun folder(name: String) = name.map { if (it in UNSAFE || it.isISOControl()) '_' else it }.joinToString("").trim().trim('.').trim().take(60)
}
