package dev.yybrowser.net

import dev.yybrowser.data.Names
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/** サーバーの証明書と、その鍵 */
class Issued(val cert: X509Certificate, val key: PrivateKey)

/** このブラウザだけが信じる証明局。サーバーの証明書を作り、自分が作ったものかを確かめる。 */
class Authority private constructor(val cert: X509Certificate, private val key: PrivateKey) {
    val fingerprint get() = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    /** [names] は、名前（`*.` も可）か IP アドレス */
    fun issue(names: List<String>, days: Long): Issued {
        val pair = keys()
        val san = Der.seq(*names.map { n ->
            Names.ip(n)?.let { Der.tag(0x87, it.address) } ?: Der.tag(0x82, n.toByteArray(Charsets.US_ASCII))
        }.toTypedArray())
        val cert = certificate(
            cert.subjectX500Principal.encoded, name(names[0].take(64)), pair.public, key, days,
            listOf(
                ext("2.5.29.19", true, Der.seq()),
                ext("2.5.29.15", true, Der.bits(byteArrayOf(0x80.toByte()), 7)),
                ext("2.5.29.37", false, Der.seq(Der.oid("1.3.6.1.5.5.7.3.1"))),
                ext("2.5.29.17", false, san),
                ext("2.5.29.35", false, Der.seq(Der.tag(0x80, keyId(this.cert.publicKey)))),
            ),
        )
        return Issued(cert, pair.private)
    }

    /** この証明局が [host] のために作った、有効な証明書か */
    fun vouches(c: X509Certificate, host: String): Boolean = covers(c, host) && c.basicConstraints < 0 && runCatching {
        c.checkValidity()
        cert.checkValidity()
        c.verify(cert.publicKey)
    }.isSuccess

    fun encode(): String = listOf(cert.encoded, key.encoded).joinToString("\n") { Base64.getEncoder().encodeToString(it) }

    companion object {
        private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)
        private val TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

        fun create(): Authority {
            val pair = keys()
            val me = name("yybrowser local CA ${DATE.format(Instant.now())}")
            val cert = certificate(
                me, me, pair.public, pair.private, 3650,
                listOf(
                    // 下にほかの証明局を作らせない
                    ext("2.5.29.19", true, Der.seq(Der.tag(1, byteArrayOf(-1)), Der.int(BigInteger.ZERO))),
                    ext("2.5.29.15", true, Der.bits(byteArrayOf(0x06), 1)),
                    ext("2.5.29.14", false, Der.tag(4, keyId(pair.public))),
                ),
            )
            return Authority(cert, pair.private)
        }

        fun decode(text: String): Authority {
            val (cert, key) = text.split('\n').map { Base64.getDecoder().decode(it) }
            return Authority(parse(cert), KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key)))
        }

        /** 証明書に書かれた名前が [host] を含むか */
        fun covers(c: X509Certificate, host: String): Boolean {
            val ip = Names.ip(host)
            return runCatching { c.subjectAlternativeNames }.getOrNull().orEmpty().any { (type, value) ->
                val v = value as? String ?: return@any false
                when {
                    type == 7 -> ip != null && Names.ip(v) == ip
                    type != 2 || ip != null -> false
                    // * は 1 段だけに当てはまる
                    v.startsWith("*.") -> host.substringAfter('.', "").equals(v.drop(2), true) && !host.startsWith('.')
                    else -> v.equals(host, true)
                }
            }
        }

        fun pem(c: X509Certificate) = pem("CERTIFICATE", c.encoded)
        fun pem(k: PrivateKey) = pem("PRIVATE KEY", k.encoded)
        private fun pem(kind: String, der: ByteArray) =
            "-----BEGIN $kind-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)}\n-----END $kind-----\n"

        private fun keys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        private fun keyId(k: PublicKey) = MessageDigest.getInstance("SHA-1").digest(k.encoded)
        private fun name(cn: String) = Der.seq(Der.tag(0x31, Der.seq(Der.oid("2.5.4.3"), Der.tag(0x0c, cn.toByteArray()))))
        private fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        private fun ext(oid: String, critical: Boolean, value: ByteArray) =
            if (critical) Der.seq(Der.oid(oid), Der.tag(1, byteArrayOf(-1)), Der.tag(4, value)) else Der.seq(Der.oid(oid), Der.tag(4, value))

        private fun certificate(issuer: ByteArray, subject: ByteArray, key: PublicKey, signer: PrivateKey, days: Long, extensions: List<ByteArray>): X509Certificate {
            val algorithm = Der.seq(Der.oid("1.2.840.10045.4.3.2"))
            // ほかの機器の時計が少し遅れていても使えるように
            val from = Instant.now().minus(Duration.ofDays(1))
            fun time(t: Instant) = Der.tag(0x17, TIME.format(t).toByteArray())
            val body = Der.seq(
                Der.tag(0xa0, Der.int(BigInteger.valueOf(2))),
                Der.int(BigInteger(127, SecureRandom()).setBit(126)),
                algorithm, issuer, Der.seq(time(from), time(from.plus(Duration.ofDays(days)))), subject, key.encoded,
                Der.tag(0xa3, Der.seq(*extensions.toTypedArray())),
            )
            val signature = Signature.getInstance("SHA256withECDSA").run { initSign(signer); update(body); sign() }
            return parse(Der.seq(body, algorithm, Der.bits(signature, 0)))
        }
    }
}

/** サーバーに名乗るための、クライアント証明書と鍵 */
class Client(val key: PrivateKey, val chain: Array<X509Certificate>) {
    val name: String get() = chain[0].subjectX500Principal.name.let { n -> Regex("""(?:^|,)CN=((?:\\.|[^,])+)""").find(n)?.groupValues?.get(1) ?: n }

    fun encode(): String = (listOf(key.encoded) + chain.map { it.encoded }).joinToString("\n") { Base64.getEncoder().encodeToString(it) }

    companion object {
        fun decode(text: String): Client {
            val parts = text.split('\n').map { Base64.getDecoder().decode(it) }
            return of(parts[0], parts.drop(1))
        }

        /** PKCS#12（.p12・.pfx）か、証明書と暗号化していない鍵の入った PEM を読む */
        fun read(file: ByteArray, password: String): Client {
            val text = file.toString(Charsets.ISO_8859_1)
            if ("-----BEGIN " in text) {
                fun blocks(kind: String) = Regex("-----BEGIN $kind-----(.*?)-----END $kind-----", RegexOption.DOT_MATCHES_ALL).findAll(text).map { Base64.getMimeDecoder().decode(it.groupValues[1]) }.toList()
                val key = blocks("PRIVATE KEY").firstOrNull() ?: throw IOException("暗号化していない鍵（PRIVATE KEY）が入っていません。.p12 か .pfx にしてください")
                return of(key, blocks("CERTIFICATE").ifEmpty { throw IOException("証明書が入っていません") })
            }
            val store = KeyStore.getInstance("PKCS12")
            val found = try {
                store.load(ByteArrayInputStream(file), password.toCharArray())
                store.aliases().toList().firstOrNull(store::isKeyEntry)?.let { (store.getKey(it, password.toCharArray()) as PrivateKey) to store.getCertificateChain(it) }
            } catch (e: Exception) {
                throw IOException("パスワードが違うか、読めない形式です")
            } ?: throw IOException("鍵の入った証明書がありません")
            return of(found.first.encoded, found.second.map { it.encoded })
        }

        private fun of(key: ByteArray, certs: List<ByteArray>): Client {
            val chain = certs.map { CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(it)) as X509Certificate }
            val kind = chain[0].publicKey.algorithm
            val k = try { KeyFactory.getInstance(kind).generatePrivate(PKCS8EncodedKeySpec(key)) } catch (e: GeneralSecurityException) { throw IOException("証明書と鍵の種類が合いません") }
            val sample = ByteArray(32)
            val algorithm = when (kind) { "RSA" -> "SHA256withRSA"; "EC" -> "SHA256withECDSA"; else -> throw IOException("この種類の鍵（$kind）は使えません") }
            val signature = Signature.getInstance(algorithm).run { initSign(k); update(sample); sign() }
            if (!Signature.getInstance(algorithm).run { initVerify(chain[0].publicKey); update(sample); verify(signature) }) throw IOException("証明書と鍵が組になっていません")
            return Client(k, chain.toTypedArray())
        }
    }
}

/** 証明書に要るだけの DER */
private object Der {
    fun tag(tag: Int, body: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(tag)
        if (body.size < 128) write(body.size) else {
            val n = BigInteger.valueOf(body.size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
            write(0x80 or n.size)
            write(n)
        }
        write(body)
    }.toByteArray()

    fun seq(vararg parts: ByteArray) = tag(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    fun int(v: BigInteger) = tag(2, v.toByteArray())
    fun bits(body: ByteArray, unused: Int) = tag(3, byteArrayOf(unused.toByte()) + body)

    fun oid(text: String): ByteArray {
        val n = text.split('.').map(String::toInt)
        return tag(6, (listOf(n[0] * 40 + n[1]) + n.drop(2)).flatMap { v ->
            generateSequence(v) { (it shr 7).takeIf { r -> r > 0 } }.mapIndexed { i, x -> ((x and 127) or if (i > 0) 128 else 0).toByte() }.toList().reversed()
        }.toByteArray())
    }
}
