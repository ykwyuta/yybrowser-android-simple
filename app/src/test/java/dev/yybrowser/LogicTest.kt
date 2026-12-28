package dev.yybrowser

import dev.yybrowser.data.Credential
import dev.yybrowser.data.Credentials
import dev.yybrowser.data.Groups
import dev.yybrowser.data.SessionGroup
import dev.yybrowser.data.LockCode
import dev.yybrowser.data.Sites
import dev.yybrowser.data.VaultIndex
import dev.yybrowser.images.NotPictures
import dev.yybrowser.images.Picture
import dev.yybrowser.images.PictureZip
import dev.yybrowser.images.head
import dev.yybrowser.net.Http
import dev.yybrowser.web.Uploads
import dev.yybrowser.web.Address
import dev.yybrowser.web.Ads
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test
    fun checksGroupNames() {
        val groups = listOf(SessionGroup("1", "仕事"), SessionGroup("2", "家"))
        assertNull(Groups.problem("趣味", groups))
        assertTrue(Groups.problem(" 仕事 ", groups) != null)
        assertNull(Groups.problem("仕事", groups, self = "1"))
        assertTrue(Groups.problem("家", groups, self = "1") != null)
        assertNull(Groups.problem("あ".repeat(Groups.MAX_NAME), groups))
        assertTrue(Groups.problem("あ".repeat(Groups.MAX_NAME + 1), groups) != null)
    }

    @Test
    fun resolvesAddresses() {
        fun r(s: String) = Address.resolve(s, false)
        assertEquals("https://example.com", r(" example.com "))
        assertEquals("https://example.com:8443/a?b=c", r("example.com:8443/a?b=c"))
        assertEquals("https://日本語.jp/", r("日本語.jp/"))
        assertEquals("http://192.168.1.1/admin", r("192.168.1.1/admin"))
        assertEquals("http://localhost:3000", r("localhost:3000"))
        assertEquals("http://a.example/", r("http://a.example/"))
        for (words in listOf("天気 東京", "kotlin", "3.14", "what is example.com", "javascript:alert(1)", "file:///etc/hosts")) {
            assertTrue(words, r(words).startsWith("https://duckduckgo.com/?q="))
        }
        assertEquals("https://duckduckgo.com/?q=a%26b+c&kp=-2", r("a&b c"))
        assertEquals("https://duckduckgo.com/?q=x&kp=1", Address.resolve("x", true))
    }

    @Test
    fun comparesOrigins() {
        assertEquals("https://example.com", Address.origin("https://Example.com:443/login?x#y"))
        assertEquals("http://example.com:8080", Address.origin("http://example.com:8080/"))
        // 名前に別のサイトを含むだけの URL を同じと見なさない
        assertEquals("https://evil.test", Address.origin("https://example.com@evil.test/"))
        assertNull(Address.origin("about:blank"))
        assertNull(Address.origin("null"))
    }

    @Test
    fun guessesRequestKinds() {
        fun k(url: String, vararg h: Pair<String, String>) = Ads.kinds(url, mapOf(*h))
        assertEquals("image", k("https://a/x", "Accept" to "image/avif,image/webp,*/*;q=0.8"))
        assertEquals("sub_frame", k("https://a/x", "accept" to "text/html,application/xhtml+xml"))
        assertEquals("script", k("https://a/x.js?v=1", "Accept" to "*/*"))
        assertEquals("xmlhttprequest", k("https://a/api", "Accept" to "*/*", "Origin" to "https://b"))
        assertEquals("script|xmlhttprequest", k("https://a/tag?id=1.5", "Accept" to "*/*"))
        assertEquals("font", k("https://a/f.woff2"))
    }

    @Test
    fun allowsSubdomains() {
        assertTrue(Ads.allowed("news.example.jp", setOf("example.jp")))
        assertFalse(Ads.allowed("notexample.jp", setOf("example.jp")))
        assertEquals("a.example", Ads.hostOf("https://a.example:8080/x?y=/z"))
    }

    @Test
    fun namesPictures() {
        assertEquals("a.jpg", Picture.withExtension("a.jpg", "image/jpeg"))
        assertEquals("a.webp", Picture.withExtension("a.jpg", "image/webp"))
        assertEquals("v1.5.png", Picture.withExtension("v1.5", "image/png"))
        assertEquals("a.gif", Picture.withExtension("a.bin", "image/gif"))
        assertEquals("image/jpeg", Picture.sniff(byteArrayOf(-1, -40, -1, -32)))
        assertEquals("image/webp", Picture.sniff("RIFF0000WEBPVP8 ".toByteArray()))
        assertNull(Picture.sniff("<html>".toByteArray()))
    }

    @Test
    fun slowsDownGuessing() {
        assertEquals(0, LockCode.waitSeconds(4, 1000, 1000))
        assertEquals(30, LockCode.waitSeconds(5, 1000, 1000))
        assertEquals(1, LockCode.waitSeconds(5, 1000, 30_999))
        assertEquals(0, LockCode.waitSeconds(5, 1000, 31_000))
        assertEquals(900, LockCode.waitSeconds(50, 1000, 0))
    }

    @Test
    fun choosesUploadTypes() {
        val ext = mapOf("png" to "image/png", "pdf" to "application/pdf")::get
        assertEquals(listOf("image/jpeg", "image/png"), Uploads.mimeTypes(listOf("image/jpeg, .PNG", "image/png"), ext))
        assertEquals(emptyList<String>(), Uploads.mimeTypes(listOf("image/png", ".unknown"), ext))
        assertEquals("*/*", Uploads.commonType(emptyList()))
        assertEquals("image/png", Uploads.commonType(listOf("image/png")))
        assertEquals("image/*", Uploads.commonType(listOf("image/png", "image/jpeg")))
        assertEquals("*/*", Uploads.commonType(listOf("image/png", "application/pdf")))
        assertEquals("a.png", Uploads.fileName("a.png", "jpg"))
        assertEquals("a.jpg", Uploads.fileName("a", "jpg"))
        assertEquals("_x.png", Uploads.fileName("../x.png", "png"))
        assertEquals("file.jpg", Uploads.fileName("", "jpg"))
    }

    @Test
    fun updatesCredentials() {
        val a = Credential("https://a.example", "me", "1", "note")
        // ログインで保存し直すと、メモは残り、前のパスワードを控える
        assertEquals(listOf(a.copy(password = "2", previous = "1")), Credentials.put(listOf(a), Credential(a.origin, "me", "2")))
        assertEquals("0", Credentials.put(listOf(a.copy(previous = "0")), Credential(a.origin, "me", "1")).single().previous)
        assertEquals(2, Credentials.put(listOf(a), Credential(a.origin, "you", "1")).size)
        // 名前のないものは、同じパスワードで名前が分かればまとめる
        assertEquals("me", Credentials.put(listOf(a.copy(user = "")), a).single().user)
        assertEquals(2, Credentials.put(listOf(a.copy(user = "")), a.copy(password = "9")).size)
        val b = a.copy(user = "you")
        assertNull(Credentials.edit(listOf(a, b), a, b))
        assertNull(Credentials.edit(listOf(a), null, a))
        assertEquals(listOf(a.copy(user = "x", note = ""), b), Credentials.edit(listOf(a, b), a, a.copy(user = "x", note = "")))
        assertFalse(a.toString().contains("note"))
    }

    @Test
    fun mergesCredentials() {
        val mine = listOf(Credential("https://a.example", "me", "1"), Credential("https://b.example", "me", "2", "memo"))
        val theirs = listOf(Credential("https://a.example", "me", "1", "x"), Credential("https://b.example", "me", "3"), Credential("https://c.example", "", "4"))
        Credentials.compare(mine, theirs).run { assertEquals(listOf(1, 1, 1), listOf(added, same, conflicts)) }
        assertEquals(listOf(mine[0].copy(note = "x"), mine[1], theirs[2]), Credentials.merge(mine, theirs, false))
        assertEquals(Credential("https://b.example", "me", "3", "memo", "2"), Credentials.merge(mine, theirs, true)[1])
        assertEquals(theirs, Credentials.merge(emptyList(), theirs, false))
    }

    @Test
    fun findsReusedPasswords() {
        fun reused(vararg c: Pair<String, String>) = Credentials.index(c.map { Credential(it.first, "u", it.second) }).map { it.reused }
        assertEquals(listOf(true, true, false), reused("https://a.example" to "1", "https://b.example" to "1", "https://c.example" to "2"))
        assertEquals(listOf(false, false), reused("https://www.a.example" to "1", "https://login.a.example:8443" to "1"))
        assertEquals(listOf(true, true), reused("https://a.example" to "1", "https://nota.example" to "1"))
        val old = VaultIndex(listOf(VaultIndex.Entry("https://a.example", "u")))
        assertTrue(old.needsBackup)
        assertFalse(old.copy(revision = 3, backedUp = 3, backupAt = 1).needsBackup)
        assertTrue(old.copy(revision = 4, backedUp = 3, backupAt = 1).needsBackup)
    }

    @Test
    fun readsCsv() {
        val google = "\uFEFFname,url,username,password,note\r\n" +
            "a,https://a.example/login,me,\"p,\"\"1\",\"two\nlines\"\r\n" +
            "app,android://x@com.example/,me,1,\r\n" +
            "a,https://a.example/other,me,different,\r\n" +
            "b,http://b.example:8080/, sp ,2 ,\r\n\r\n" +
            "c,https://c.example/,me,,"
        val c = Credentials.fromCsv(google)
        assertEquals(
            listOf(Credential("https://a.example", "me", "p,\"1", "two\nlines"), Credential("http://b.example:8080", " sp ", "2 ")),
            c.credentials,
        )
        assertEquals(2, c.skipped)
        assertEquals(1, c.repeated)
        assertEquals("p", Credentials.fromCsv("folder,login_uri,login_username,login_password\n,https://a.example,u,p").credentials.single().password)
        for (bad in listOf("", "a,b\n1,2", "url,username,password\nhttps://a.example,u,\"cut")) {
            assertTrue(bad, runCatching { Credentials.fromCsv(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun generatesPasswords() {
        val made = List(200) { Credentials.generate(8, true) }
        assertEquals(200, made.toSet().size)
        for (p in made) {
            assertEquals(8, p.length)
            assertTrue(p, p.any { it.isUpperCase() } && p.any { it.isLowerCase() } && p.any { it.isDigit() } && p.any { it in Credentials.SYMBOLS })
        }
        assertTrue(Credentials.generate(64, false).all { it.isLetterOrDigit() })
    }

    @Test
    fun checksLockCodes() {
        assertTrue(LockCode.valid("02471936"))
        for (bad in listOf("", "0247193", "024719360", "0247193a", "０２４７１９３６")) assertFalse(bad, LockCode.valid(bad))
        for (weak in listOf("00000000", "12345678", "87654321")) assertTrue(weak, LockCode.weak(weak))
        for (fine in listOf("02471936", "12345679", "11111112")) assertFalse(fine, LockCode.weak(fine))
    }

    @Test
    fun limitsReferer() {
        val page = "https://a.example/secret?q=1#x"
        assertEquals("https://a.example/secret?q=1", Http.refererFor(page, URL("https://a.example/i.png")))
        assertEquals("https://a.example/", Http.refererFor(page, URL("https://b.example/i.png")))
        assertNull(Http.refererFor(page, URL("http://b.example/i.png")))
        assertNull(Http.refererFor("", URL("https://b.example/")))
    }

    @Test
    fun findsSiteTargets() {
        assertEquals("site.example", Sites.clean("https://site.example/ja"))
        assertEquals("example.com", Sites.clean(" WWW.Example.com:8443/a?b#c "))
        assertEquals("xn--wgv71a119e.jp", Sites.clean("日本語.jp"))
        assertEquals("evil.test", Sites.clean("https://site.example@evil.test/"))
        for (bad in listOf("", "art", "a b.com", ".com", "about:blank", "https://")) assertNull(bad, Sites.clean(bad))
        val (a, b) = "a" to "b"
        val all = mapOf("site.example" to a, "img.site.example" to b)
        fun f(host: String) = Sites.find(host, all)?.value
        assertEquals(listOf(a, a, b, b), listOf("site.example", "images-ng.site.example", "img.site.example", "x.img.site.example").map(::f))
        assertEquals(listOf(null, null, null), listOf("notsite.example", "site.example.evil.test", "").map(::f))
        assertEquals(listOf("a_b", "", "_.._x", "絵 1"), listOf(" a/b. ", "..", "/../x", "絵 1").map(Sites::folder))
    }

    @Test
    fun readsPictureZips() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
        fun <T> zip(charset: java.nio.charset.Charset, vararg files: Pair<String, ByteArray>, test: (PictureZip) -> T): T {
            val f = java.io.File.createTempFile("test", ".zip")
            try {
                ZipOutputStream(f.outputStream(), charset).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b) } }
                assertTrue(PictureZip.matches(f.inputStream().use { it.head() }))
                return PictureZip(f).use(test)
            } finally {
                f.delete()
            }
        }
        for (c in listOf("UTF-8", "windows-31j")) zip(charset(c), "本/" to ByteArray(0), "本/表紙.jpg" to png, "b?.png" to png, "__MACOSX/本/._表紙.jpg" to ByteArray(9), "本/Thumbs.db" to ByteArray(9)) { z ->
            z.check()
            // 中身に合わせて拡張子を直す
            assertEquals(listOf("表紙.png", "b_.png"), z.entries.map { z.read(it).name })
            assertEquals(2, z.entries.map(PictureZip::key).toSet().size)
        }
        for (bad in listOf(arrayOf("a.png" to png, "b.png" to "text".toByteArray()), arrayOf("a/" to ByteArray(0)))) {
            zip(Charsets.UTF_8, *bad) { z -> assertThrows(NotPictures::class.java) { z.check() } }
        }
        zip(Charsets.UTF_8, "a.png" to png) { z -> assertThrows(java.io.IOException::class.java) { z.read(z.entries[0].apply { crc = 1 }) } }
        assertTrue(PictureZip.likely("a.ZIP", "application/octet-stream") && PictureZip.likely("a", "application/zip"))
        assertFalse(PictureZip.likely("a.png", "image/png") || PictureZip.matches(png))
    }

    @Test
    fun recognizesPictureDownloads() {
        assertTrue(Picture.unknown("a.bin", "application/octet-stream") && Picture.unknown("a", null))
        assertFalse(Picture.unknown("a.pdf", "application/octet-stream") || Picture.unknown("a.bin", "text/plain"))
        assertTrue(Picture.likely("a", "image/png") && Picture.likely("a.JPG", "application/octet-stream") && Picture.likely("a.webp", null))
        assertFalse(Picture.likely("a.png", "application/zip") || Picture.likely("a.svg", "image/svg+xml") || Picture.likely("a.pdf", null) || Picture.likely("a", null))
    }
}
