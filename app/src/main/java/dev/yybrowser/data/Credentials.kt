package dev.yybrowser.data

import dev.yybrowser.web.Address
import java.security.SecureRandom
import kotlinx.serialization.Serializable

@Serializable
data class Credential(
    val origin: String,
    val user: String,
    val password: String,
    val note: String = "",
    /** 変える前のパスワード。サイトの側の変更が失敗したときのために残す */
    val previous: String = "",
) {
    fun same(o: Credential) = origin == o.origin && user == o.user

    // うっかりログなどに出さない
    override fun toString() = "Credential($origin)"
}

/** 認証情報の一覧の操作（保存先によらない部分）。 */
object Credentials {
    fun put(all: List<Credential>, c: Credential): List<Credential> {
        // 新しいパスワードを作ったときに名前が分からなかったものは、名前の分かったほうにまとめる
        val old = all.find { it.same(c) }
            ?: all.find { it.origin == c.origin && it.user.isEmpty() && it.password == c.password }
            ?: return all + c
        return all.map { if (it === old) changed(old, c.copy(note = c.note.ifEmpty { old.note })) else it }
    }

    /** 同じサイト・同じ名前がほかにあれば null */
    fun edit(all: List<Credential>, old: Credential?, new: Credential): List<Credential>? {
        if (all.any { it.same(new) && old?.same(it) != true }) return null
        if (all.none { old?.same(it) == true }) return all + new
        return all.map { if (old?.same(it) == true) changed(it, new) else it }
    }

    private fun changed(old: Credential, new: Credential) =
        new.copy(previous = if (new.password == old.password) old.previous else old.password)

    /** 取り込むと、増えるもの・すでに同じもの・パスワードが違うものの数 */
    class Difference(val added: Int, val same: Int, val conflicts: Int)

    fun compare(mine: List<Credential>, theirs: List<Credential>): Difference {
        val have = mine.associateBy { it.origin to it.user }
        val found = theirs.map { t -> have[t.origin to t.user]?.let { it.password == t.password } }
        return Difference(found.count { it == null }, found.count { it == true }, found.count { it == false })
    }

    /** パスワードが違うものは、[replace] のときだけ [theirs] のほうにする。 */
    fun merge(mine: List<Credential>, theirs: List<Credential>, replace: Boolean): List<Credential> {
        val out = mine.associateByTo(LinkedHashMap()) { it.origin to it.user }
        for (t in theirs) {
            val m = out[t.origin to t.user]
            out[t.origin to t.user] = when {
                m == null -> t
                m.password == t.password -> m.copy(note = m.note.ifEmpty { t.note }, previous = m.previous.ifEmpty { t.previous })
                replace -> changed(m, t.copy(note = t.note.ifEmpty { m.note }))
                else -> m
            }
        }
        return out.values.toList()
    }

    fun index(all: List<Credential>): List<VaultIndex.Entry> {
        val hosts = all.groupBy({ it.password }, { host(it.origin) })
        return all.map { c ->
            val h = host(c.origin)
            VaultIndex.Entry(c.origin, c.user, hosts[c.password].orEmpty().any { !related(h, it) })
        }
    }

    private fun host(origin: String) = origin.substringAfter("://").substringBefore(':').removePrefix("www.")

    /** example.com と login.example.com は、同じサイトと見なす */
    private fun related(a: String, b: String) = a == b || a.endsWith(".$b") || b.endsWith(".$a")

    // ---- CSV ----

    /** [skipped] は Web のサイトでない（アプリ用など）かパスワードのない行、[repeated] は同じサイト・同じ名前でパスワードの違う行の数 */
    class Csv(val credentials: List<Credential>, val skipped: Int, val repeated: Int)

    /** Google パスワードマネージャーなどが書き出した CSV。見出しの行で列を見分ける。 */
    fun fromCsv(text: String): Csv {
        val rows = rows(text.removePrefix("\uFEFF")).filter { r -> r.any { it.isNotBlank() } }
        val head = rows.firstOrNull().orEmpty().map { it.trim().lowercase() }
        fun column(vararg names: String) = head.indexOfFirst { it in names }
        val url = column("url", "login_uri", "website")
        val user = column("username", "login_username")
        val password = column("password", "login_password")
        val note = column("note", "notes")
        require(url >= 0 && user >= 0 && password >= 0) { "url・username・password の列がある CSV ではありません" }
        val out = LinkedHashMap<Pair<String, String>, Credential>()
        var skipped = 0
        var repeated = 0
        for (r in rows.drop(1)) {
            val origin = Address.origin(r.getOrElse(url) { "" }.trim())
            val p = r.getOrElse(password) { "" }
            if (origin == null || p.isEmpty()) { skipped++; continue }
            val c = Credential(origin, r.getOrElse(user) { "" }, p, if (note < 0) "" else r.getOrElse(note) { "" })
            val first = out.putIfAbsent(origin to c.user, c)
            if (first != null && first.password != p) repeated++
        }
        return Csv(out.values.toList(), skipped, repeated)
    }

    private fun rows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        fun endCell() { row.add(cell.toString()); cell.clear() }
        fun endRow() { endCell(); rows.add(row); row = mutableListOf() }
        while (i < text.length) {
            val c = text[i++]
            when {
                quoted && c == '"' -> if (text.getOrNull(i) == '"') { cell.append('"'); i++ } else quoted = false
                quoted -> cell.append(c)
                c == '"' && cell.isEmpty() -> quoted = true
                c == ',' -> endCell()
                c == '\n' -> endRow()
                c == '\r' -> { if (text.getOrNull(i) == '\n') i++; endRow() }
                else -> cell.append(c)
            }
        }
        require(!quoted) { "CSV が途中で切れています" }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    // ---- 作る ----

    const val SYMBOLS = "-_.!@#$%&*+=?"
    private val random by lazy { SecureRandom() }

    /** 大文字・小文字・数字（と記号）を必ず 1 つは含む。見間違えやすい I l 1 O 0 は使わない。 */
    fun generate(length: Int, symbols: Boolean): String {
        val sets = listOfNotNull("ABCDEFGHJKLMNPQRSTUVWXYZ", "abcdefghijkmnopqrstuvwxyz", "23456789", SYMBOLS.takeIf { symbols })
        require(length >= sets.size)
        val any = sets.joinToString("")
        while (true) {
            val p = String(CharArray(length) { any[random.nextInt(any.length)] })
            if (sets.all { s -> p.any { it in s } }) return p
        }
    }
}
