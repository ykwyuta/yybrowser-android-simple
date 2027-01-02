package dev.yybrowser.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.yybrowser.data.ClientCert
import dev.yybrowser.data.DnsRecord
import dev.yybrowser.data.HeaderLines
import dev.yybrowser.data.Names
import dev.yybrowser.data.Network
import dev.yybrowser.data.ProxyKind
import dev.yybrowser.data.ReverseRoute
import dev.yybrowser.data.Sites
import dev.yybrowser.data.Upstream
import dev.yybrowser.net.Authority
import dev.yybrowser.net.Client
import dev.yybrowser.net.Relay
import dev.yybrowser.net.readAtMost
import dev.yybrowser.web.Browser
import dev.yybrowser.web.Space
import java.text.DateFormat
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** プロキシ・リバースプロキシ・DNS・証明書の設定 */
@Composable
fun NetworkScreen(browser: Browser, back: () -> Unit) = Page("プロキシと DNS", back) {
    val net = browser.store.settings.network
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 80.dp)) {
        if (!browser.app.gateway.supported) return@Column Text("今の Android System WebView では使えません。Play ストアで更新してください。")
        Note("変えた設定は、次の読み込みから効きます。開いているページは読み込み直してください。")
        Proxies(browser, net)
        Rules(browser, net)
        Routes(browser, net)
        Dns(browser, net)
        Clients(browser, net)
        Certificates(browser)
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Entry(title: String, detail: String, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
    Text(title)
    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Radio(label: String, on: Boolean, pick: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = pick), verticalAlignment = Alignment.CenterVertically) {
    RadioButton(on, pick)
    Text(label)
}

private fun Network.label(id: String?) = when (id) {
    null -> "ブラウザ全体に従う（${if (browser == Network.DIRECT) "使わない" else proxies.firstOrNull { it.id == browser }?.name.orEmpty()}）"
    Network.DIRECT -> "プロキシを使わない"
    else -> proxies.firstOrNull { it.id == id }?.name ?: "設定がありません（つなぎません）"
}

/** 使うプロキシを選ぶ。[inherit] なら、上の設定に従う（null）も選べる */
@Composable
private fun Choices(net: Network, value: String?, inherit: Boolean, pick: (String?) -> Unit) = Column {
    for (id in listOfNotNull(Network.DIRECT) + net.proxies.map { it.id }) {
        if (inherit && id == Network.DIRECT) Radio(net.label(null), value == null) { pick(null) }
        Radio(net.label(id), value == id) { pick(id) }
    }
    if (net.proxies.isEmpty()) Note("プロキシがまだありません。メニューの「プロキシと DNS」で足してください。")
}

// ---- プロキシ ----

@Composable
private fun Proxies(browser: Browser, net: Network) {
    var editing by remember { mutableStateOf<Upstream?>(null) }
    Section("プロキシ")
    net.proxies.forEach { u -> Entry(u.name, "${u.kind.name}・${u.host}:${u.port}" + if (u.user.isEmpty()) "" else "・${u.user}") { editing = u } }
    OutlinedButton({ editing = Upstream(UUID.randomUUID().toString(), "", ProxyKind.HTTP, "", ProxyKind.HTTP.port) }) { Text("プロキシを足す") }
    editing?.let { ProxyDialog(browser, net, it) { editing = null } }
}

@Composable
private fun ProxyDialog(browser: Browser, net: Network, old: Upstream, close: () -> Unit) {
    val gateway = browser.app.gateway
    val exists = net.proxies.any { it.id == old.id }
    var name by remember { mutableStateOf(old.name) }
    var kind by remember { mutableStateOf(old.kind) }
    var host by remember { mutableStateOf(old.host) }
    var port by remember { mutableStateOf(old.port.toString()) }
    var user by remember { mutableStateOf(old.user) }
    var password by remember { mutableStateOf(gateway.password(old.id)) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val at = host.trim().lowercase().let { h -> if (Names.ip(h) != null) h.removeSurrounding("[", "]") else Names.clean(h) ?: h.takeIf { it == "localhost" } }
    val number = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val now = if (at != null && number != null && ':' !in user) Upstream(old.id, name.trim().ifEmpty { at }, kind, at, number, user.trim()) else null
    Dialog(if (exists) "プロキシ" else "プロキシを足す", close, "保存", {
        gateway.setPassword(old.id, if (user.isBlank()) "" else password)
        browser.changeNetwork { n -> n.copy(proxies = if (exists) n.proxies.map { if (it.id == old.id) now!! else it } else n.proxies + now!!) }
        close()
    }, enabled = now != null) {
        ProxyKind.entries.forEach { k -> Radio(k.label, kind == k) { if (port == kind.port.toString()) port = k.port.toString(); kind = k } }
        Field(host, { host = it }, "サーバー", hint = "例: proxy.example.com", error = if (host.isNotBlank() && at == null) "名前か IP アドレスを入れてください" else null)
        Field(port, { port = it }, "ポート", keyboard = KeyboardType.Number, error = if (number == null) "1〜65535 の数字を入れてください" else null)
        Field(name, { name = it }, "表示する名前（省けます）")
        Field(user, { user = it }, "ユーザー名（要らなければ空）", error = if (':' in user) "「:」は使えません" else null)
        if (user.isNotBlank()) SecretField(password, { password = it }, "パスワード")
        if (kind != ProxyKind.HTTPS && user.isNotBlank()) Note("この種類では、ユーザー名とパスワードがプロキシまで暗号化されずに流れます。")
        TextButton({
            busy = true
            result = null
            browser.scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { gateway.test(now!!, password) } }
                result = r.fold({ "つながりました" }, { "つながりません: ${it.message ?: it.javaClass.simpleName}" })
                busy = false
            }
        }, enabled = now != null && !busy) { Text(if (busy) "確かめています…" else "duckduckgo.com につないで確かめる") }
        result?.let { Text(it) }
        if (exists) {
            // 使っている所を残して消すと、知らないうちに直接つながりかねない
            if (net.uses(old.id)) Note("使っている所があるので、消せません。先に、下の「使うプロキシ」で別のものに変えてください。")
            else TextButton({ gateway.setPassword(old.id, ""); browser.changeNetwork { n -> n.copy(proxies = n.proxies.filterNot { it.id == old.id }) }; close() }) { Text("このプロキシを消す") }
        }
    }
}

@Composable
private fun Rules(browser: Browser, net: Network) {
    var all by remember { mutableStateOf(false) }
    var space by remember { mutableStateOf<Space?>(null) }
    var site by remember { mutableStateOf<String?>(null) }
    Section("使うプロキシ")
    Note("サイト、タブのグループ、ブラウザ全体の順に優先します。")
    Entry("ブラウザ全体", net.label(net.browser)) { all = true }
    Text("タブのグループ別", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    for (s in Space.FIXED + browser.store.settings.groups.map { Space.Group(it.id) }) Entry(browser.label(s), net.label(net.spaces[s.key])) { space = s }
    Text("サイト別", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    Note("見ているページのドメインで決めます（サブドメインも含みます）。画像などが別のドメインにあっても、ページと同じプロキシを通します。")
    net.sites.toSortedMap().forEach { (host, id) -> Entry(host, net.label(id)) { site = host } }
    OutlinedButton({ site = "" }) { Text("サイトを足す") }
    if (net.proxied) Note("プロキシを使う間は、元の IP アドレスが漏れないよう、ページの WebRTC（ビデオ通話など）を止めます。家の中のアドレス（192.168.… など）は、サイト別に指定したときだけプロキシを通します。")

    if (all) Dialog("ブラウザ全体のプロキシ", { all = false }, null, dismiss = "閉じる") {
        Choices(net, net.browser, false) { id -> browser.changeNetwork { it.copy(browser = id ?: Network.DIRECT) }; all = false }
    }
    space?.let { SpaceProxyDialog(browser, it) { space = null } }
    site?.let { SiteProxyDialog(browser, it) { site = null } }
}

@Composable
fun SpaceProxyDialog(browser: Browser, space: Space, close: () -> Unit) {
    val net = browser.store.settings.network
    Dialog("「${browser.label(space)}」のプロキシ", close, null, dismiss = "閉じる") {
        Choices(net, net.spaces[space.key], true) { id ->
            browser.changeNetwork { it.copy(spaces = if (id == null) it.spaces - space.key else it.spaces + (space.key to id)) }
            close()
        }
    }
}

/** [site] が空なら、ドメインも入力する */
@Composable
fun SiteProxyDialog(browser: Browser, site: String, close: () -> Unit) {
    val net = browser.store.settings.network
    var host by remember { mutableStateOf(site) }
    var value by remember { mutableStateOf(net.sites[site]) }
    val name = Names.clean(host) ?: Sites.clean(host)?.takeIf { Names.ip(it) != null }
    Dialog(if (site.isEmpty()) "サイトを足す" else "$site のプロキシ", close, "保存", {
        browser.changeNetwork { n ->
            val v = value
            n.copy(sites = if (v == null) n.sites - name!! else n.sites + (name!! to v))
        }
        close()
    }, enabled = name != null && (site.isNotEmpty() || value != null)) {
        if (site.isEmpty()) Field(host, { host = it }, "ドメイン", hint = "例: example.com", error = if (host.isNotBlank() && name == null) "ドメインを入れてください" else null)
        if (site.isNotEmpty()) Radio("サイト別に決めない", value == null) { value = null }
        Choices(net, value, false) { value = it }
        Note("このドメインのページが読み込むものは、別のドメインの画像なども、同じプロキシを通します。")
    }
}

// ---- リバースプロキシ ----

@Composable
private fun Routes(browser: Browser, net: Network) {
    var editing by remember { mutableStateOf<ReverseRoute?>(null) }
    Section("リバースプロキシ")
    Note("決めた名前で開くと、このブラウザが受けて、転送先に渡します。https でも開けます（証明書は自動で作ります）。名前は下の DNS に入れなくても使えます。ほかのアプリや機器からは使えません。")
    net.routes.sortedWith(compareBy({ it.host }, { it.path })).forEach { r ->
        Entry("${r.host}${r.path.takeIf { it != "/" }.orEmpty()}" + if (r.enabled) "" else "（切）", "→ ${r.target}") { editing = r }
    }
    OutlinedButton({ editing = ReverseRoute(UUID.randomUUID().toString(), "", "/", "") }) { Text("転送を足す") }
    editing?.let { RouteDialog(browser, net, it) { editing = null } }
}

@Composable
private fun RouteDialog(browser: Browser, net: Network, old: ReverseRoute, close: () -> Unit) {
    val gateway = browser.app.gateway
    val exists = net.routes.any { it.id == old.id }
    var host by remember { mutableStateOf(old.host) }
    var path by remember { mutableStateOf(old.path) }
    var target by remember { mutableStateOf(old.target) }
    var keep by remember { mutableStateOf(old.keepHost) }
    var insecure by remember { mutableStateOf(old.insecure) }
    var enabled by remember { mutableStateOf(old.enabled) }
    var rewrite by remember { mutableStateOf(old.rewrite) }
    var user by remember { mutableStateOf(old.user) }
    var password by remember { mutableStateOf(gateway.password(old.id)) }
    var send by remember { mutableStateOf(gateway.password(old.id + Relay.HEADERS)) }
    var reply by remember { mutableStateOf(old.reply) }
    val name = Names.clean(host, wildcard = true)
    val from = Names.path(path)
    val to = Names.target(target, wildcard = name?.startsWith("*.") == true)
    val lines = HeaderLines.parse(send) != null && HeaderLines.parse(reply) != null && ':' !in user
    val taken = net.routes.any { it.id != old.id && it.host == name && it.path.trimEnd('/') == from?.trimEnd('/') }
    Dialog(if (exists) "転送" else "転送を足す", close, "保存", {
        val r = ReverseRoute(old.id, name!!, from!!, to!!, keep, insecure && to.startsWith("https:", true), enabled, rewrite, user.trim(), reply.trim())
        gateway.setPassword(old.id, if (user.isBlank()) "" else password)
        gateway.setPassword(old.id + Relay.HEADERS, send.trim())
        browser.changeNetwork { n -> n.copy(routes = if (exists) n.routes.map { if (it.id == old.id) r else it } else n.routes + r) }
        close()
    }, enabled = name != null && from != null && to != null && !taken && lines) {
        Field(host, { host = it }, "開くときの名前", hint = "例: app.home.test か *.home.test", error = when {
            host.isNotBlank() && name == null -> "app.home.test のような、「.」の入った名前にしてください"
            taken -> "同じ名前とパスの転送があります"
            else -> null
        })
        Field(path, { path = it }, "パス（ここから下を転送）", error = if (from == null) "使えない文字があります" else null)
        Field(target, { target = it }, "転送先", keyboard = KeyboardType.Uri, hint = "例: http://192.168.1.10:3000", error = if (target.isNotBlank() && to == null) "http:// か https:// の URL を入れてください" else null)
        Note("転送先にパスを書くと（例: http://…:3000/app/）、上のパスをそれに置き換えて渡します。書かなければ、そのまま渡します。")
        if (name?.startsWith("*.") == true) Note("転送先の名前に * を書くと、当てはまった部分が入ります。例: $name → http://*.lan:8080 なら、nas${name.drop(1)} は http://nas.lan:8080 に渡します。")
        SwitchRow("使う", enabled) { enabled = it }
        SwitchRow("ページの中の URL を直す", rewrite, "HTML・CSS・JavaScript・JSON に書かれた転送先の URL やパスを、開いた名前とパスに合わせます。表示や動きがおかしいときは切ってみてください") { rewrite = it }
        SwitchRow("元の名前を Host で渡す", keep, "切っている間は、転送先の名前を渡します。ログインや転送がうまくいかないサーバーでは入れてみてください") { keep = it }
        if (to?.startsWith("https:", true) == true) SwitchRow("転送先の証明書を確かめない", insecure, "途中で盗み見や書き換えをされても気づけません。家の中の機器だけに使ってください") { insecure = it }
        Text("転送先に自動で送るもの", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
        Field(user, { user = it }, "ユーザー名（Basic 認証）", keyboard = KeyboardType.Ascii, error = if (':' in user) "「:」は使えません" else null)
        if (user.isNotBlank()) SecretField(password, { password = it }, "パスワード")
        Lines(send, { send = it }, "送るヘッダー", "例: X-Api-Key: abc")
        Note("別のサイトのページからの要求には付けません（リンクで開いたときは付けます）。暗号化して保存します。")
        if (to?.startsWith("http:", true) == true && (user.isNotBlank() || send.isNotBlank())) Note("転送先までは暗号化されません。")
        Lines(reply, { reply = it }, "答えに付けるヘッダー", "例: X-Frame-Options:")
        Note("1 行に 1 つ、「名前: 値」の形で書きます。値を空にすると、そのヘッダーを消します。")
        if (exists) TextButton({ gateway.setPassword(old.id, ""); gateway.setPassword(old.id + Relay.HEADERS, ""); browser.changeNetwork { n -> n.copy(routes = n.routes.filterNot { it.id == old.id }) }; close() }) { Text("この転送を消す") }
    }
}

@Composable
private fun Lines(value: String, onChange: (String) -> Unit, label: String, hint: String) {
    val bad = HeaderLines.parse(value) == null
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = { Text(hint) }, isError = bad, minLines = 2,
        supportingText = if (bad) { { Text("「名前: 値」の形で、英数字と記号で書いてください。Host や Content-Length などは変えられません") } } else null,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
    )
}

// ---- DNS ----

@Composable
private fun Dns(browser: Browser, net: Network) {
    var editing by remember { mutableStateOf<DnsRecord?>(null) }
    Section("DNS")
    Note("このブラウザの中だけで、名前を決めた IP アドレスにつなぎます。ないものは、ふだんの DNS で調べます。")
    net.dns.sortedBy { it.name }.forEach { d -> Entry(d.name, d.address) { editing = d } }
    OutlinedButton({ editing = DnsRecord("", "") }) { Text("名前を足す") }
    editing?.let { old ->
        var name by remember { mutableStateOf(old.name) }
        var address by remember { mutableStateOf(old.address) }
        val n = Names.clean(name, wildcard = true)
        val a = Names.ip(address.trim())?.hostAddress?.substringBefore('%')
        val taken = n != old.name && net.dns.any { it.name == n }
        val close = { editing = null }
        Dialog(if (old.name.isEmpty()) "名前を足す" else "名前", close, "保存", {
            browser.changeNetwork { x -> x.copy(dns = x.dns - old + DnsRecord(n!!, a!!)) }
            close()
        }, enabled = n != null && a != null && !taken) {
            Field(name, { name = it }, "名前", hint = "例: nas.home.test か *.home.test", error = when {
                name.isNotBlank() && n == null -> "nas.home.test のような、「.」の入った名前にしてください"
                taken -> "同じ名前があります"
                else -> null
            })
            Field(address, { address = it }, "IP アドレス", hint = "例: 192.168.1.10", error = if (address.isNotBlank() && a == null) "IP アドレスを入れてください" else null)
            if (n != null && net.hosts(n)) Note("同じ名前のリバースプロキシがあるので、そちらを先に使います。")
            if (old.name.isNotEmpty()) TextButton({ browser.changeNetwork { x -> x.copy(dns = x.dns - old) }; close() }) { Text("この名前を消す") }
        }
    }
}

// ---- クライアント証明書 ----

@Composable
private fun Clients(browser: Browser, net: Network) {
    val gateway = browser.app.gateway
    var file by remember { mutableStateOf<ByteArray?>(null) }
    var showing by remember { mutableStateOf<ClientCert?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) browser.scope.launch {
            file = withContext(Dispatchers.IO) { runCatching { browser.activity.contentResolver.openInputStream(uri)!!.use { it.readAtMost(1024 * 1024) } }.getOrNull() }
            if (file == null) browser.notice("ファイルを読めません")
        }
    }
    fun date(t: Long) = (if (t < System.currentTimeMillis()) "期限切れ: " else "期限: ") + DateFormat.getDateInstance().format(t)
    Section("クライアント証明書")
    Note("サーバーが求めたときに、登録したドメイン（サブドメインも含みます）にだけ送ります。プロキシを使うかどうかに関わらず働きます。どのタブのグループでも同じものを送るので、同じ利用者だとサイトに分かります。")
    net.clients.sortedBy { it.site }.forEach { c -> Entry(c.site, "${c.name}・${date(c.expires)}") { showing = c } }
    OutlinedButton({ runCatching { open.launch(arrayOf("*/*")) }.onFailure { browser.notice("ファイルを選ぶ画面を開けません") } }) { Text("証明書のファイルを登録") }

    showing?.let { c ->
        Confirm("クライアント証明書を消す", "${c.site} に送る「${c.name}」を、このアプリから消します。元のファイルがなければ、登録し直せません。", "消す", { showing = null }) {
            browser.changeNetwork { n -> n.copy(clients = n.clients.filterNot { it.id == c.id }) }
            gateway.setPassword(c.id, "")
            gateway.forgetClients()
        }
    }
    file?.let { bytes ->
        var site by remember { mutableStateOf(browser.current?.url?.let(Sites::clean).orEmpty()) }
        var password by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        val name = Names.clean(site) ?: Sites.clean(site)?.takeIf { Names.ip(it) != null }
        val old = net.clients.firstOrNull { it.site == name }
        Dialog("証明書を登録", { file = null }, if (old == null) "登録" else "置き換える", {
            busy = true
            browser.scope.launch {
                runCatching { withContext(Dispatchers.IO) { Client.read(bytes, password) } }.onSuccess { c ->
                    val id = UUID.randomUUID().toString()
                    gateway.setPassword(id, c.encode())
                    browser.changeNetwork { n -> n.copy(clients = n.clients.filterNot { it.site == name } + ClientCert(id, name!!, c.name, c.chain[0].notAfter.time)) }
                    old?.let { gateway.setPassword(it.id, "") }
                    gateway.forgetClients()
                    file = null
                    browser.notice("「${c.name}」を $name に登録しました")
                }.onFailure { error = it.message ?: "読めません" }
                busy = false
            }
        }, enabled = name != null && !busy) {
            Field(site, { site = it }, "送る相手のドメイン", hint = "例: intra.example.com", error = if (site.isNotBlank() && name == null) "ドメインを入れてください" else null)
            SecretField(password, { password = it; error = null }, "ファイルのパスワード", error = error)
            Note("使えるのは .p12・.pfx と、暗号化していない鍵の入った PEM です。鍵は暗号化してこのアプリの中に置きます。登録したら、元のファイルは安全な場所に移すか、消してください。")
            if (old != null) Note("「${old.name}」が登録されています。置き換えます。")
        }
    }
}

// ---- 証明書 ----

private class Export(val name: String, val text: String)

@Composable
private fun Certificates(browser: Browser) {
    val gateway = browser.app.gateway
    var ca by remember { mutableStateOf<Authority?>(null) }
    LaunchedEffect(browser.store.settings.network) { ca = withContext(Dispatchers.IO) { gateway.known() } }
    var making by remember { mutableStateOf(false) }
    var renewing by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf<Export?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        val e = export
        export = null
        if (uri == null || e == null) return@rememberLauncherForActivityResult
        browser.scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { browser.activity.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(e.text.toByteArray()) } }.isSuccess }
            browser.notice(if (ok) "${e.name} を保存しました" else "保存できませんでした")
        }
    }
    fun out(e: Export) {
        export = e
        runCatching { save.launch(e.name) }.onFailure { browser.notice("保存先を選ぶ画面を開けません") }
    }
    fun work(block: () -> Unit) = browser.scope.launch {
        runCatching { withContext(Dispatchers.IO) { block() } }.onFailure { browser.notice("証明書を作れません: ${it.message}") }
        ca = gateway.known()
    }

    Section("証明書")
    Note("このブラウザだけが信じる証明局です。秘密の鍵は、端末の安全な領域の鍵で暗号化して、このアプリの中に置きます。")
    val now = ca
    if (now == null) {
        Text("まだありません。リバースプロキシを https で開くか、ここで作ると用意します。")
        OutlinedButton({ work { gateway.authority() } }) { Text("証明局を作る") }
        return
    }
    Text("期限: ${DateFormat.getDateInstance().format(now.cert.notAfter)}")
    SelectionContainer { Text("SHA-256: ${now.fingerprint}", style = MaterialTheme.typography.bodySmall) }
    OutlinedButton({ making = true }) { Text("サーバー用の証明書を作る") }
    OutlinedButton({ out(Export("yybrowser-ca.crt", Authority.pem(now.cert))) }) { Text("証明局の証明書を書き出す") }
    TextButton({ renewing = true }) { Text("証明局を作り直す") }

    if (renewing) Confirm("証明局を作り直す", "今の証明局で作った証明書は、このブラウザでも使えなくなります。リバースプロキシの証明書は、自動で作り直します。", "作り直す", { renewing = false }) { work { gateway.renew() } }
    if (making) {
        var text by remember { mutableStateOf("") }
        val parts = text.split(',', '、', ' ', '\n').filter { it.isNotBlank() }
        val names = parts.mapNotNull { Names.ip(it)?.hostAddress ?: Names.clean(it, wildcard = true) }.distinct()
        Dialog("サーバー用の証明書", { making = false }, "保存先を選ぶ", {
            making = false
            browser.scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { now.issue(names, SERVER_DAYS).let { Authority.pem(it.cert) + Authority.pem(now.cert) + Authority.pem(it.key) } }
                }.onSuccess { out(Export("${names[0].replace("*.", "wildcard.").replace(':', '-')}.pem", it)) }.onFailure { browser.notice("証明書を作れません: ${it.message}") }
            }
        }, enabled = names.isNotEmpty() && names.size == parts.size) {
            Text("家のサーバーなどに入れると、このブラウザから警告なしで https で開けます。")
            Field(text, { text = it }, "名前か IP アドレス（「,」で区切る）", hint = "例: nas.home.test, 192.168.1.10", error = if (names.size != parts.size) "使えない名前があります" else null)
            Note("証明書と秘密の鍵を、1 つの PEM ファイルに入れます（期限は約 2 年）。鍵は暗号化されません。サーバーに入れたら、ファイルを消してください。アプリには残しません。")
        }
    }
}

/** Apple の機器が、自分で入れた証明局のものに許す長さ（825 日）より短く */
private const val SERVER_DAYS = 820L
