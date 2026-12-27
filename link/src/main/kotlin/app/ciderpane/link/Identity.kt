package app.ciderpane.link

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec

fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").apply { parts.forEach(::update) }.digest()

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun String.fromHex(): ByteArray {
    require(length % 2 == 0 && all { it in '0'..'9' || it in 'a'..'f' }) { "not hex" }
    return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** What a device is known by: the SHA-256 of its public key, in hex. */
val PublicKey.id: String get() = sha256(encoded).toHex()

/** This device's own key, and the certificate it shows for it. */
class Identity(val key: PrivateKey, val certificate: X509Certificate) {
    val id: String = certificate.publicKey.id

    /** The certificate and then the private key, each after its length. Seal it before it is stored. */
    fun toBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in listOf(certificate.encoded, key.encoded)) {
            repeat(4) { out.write(part.size ushr (8 * it)) }
            out.write(part)
        }
        return out.toByteArray()
    }

    companion object {
        fun create(): Identity {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            return Identity(pair.private, selfSigned(pair, "Ciderpane"))
        }

        fun fromBytes(bytes: ByteArray): Identity {
            var at = 0
            fun part(): ByteArray {
                val size = (0..3).fold(0) { sum, i -> sum or ((bytes[at + i].toInt() and 0xFF) shl (8 * i)) }
                return bytes.copyOfRange(at + 4, at + 4 + size).also { at += 4 + size }
            }
            val certificate = readCertificate(part())
            return Identity(KeyFactory.getInstance(certificate.publicKey.algorithm).generatePrivate(PKCS8EncodedKeySpec(part())), certificate)
        }
    }
}

fun readCertificate(der: ByteArray): X509Certificate =
    CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

/** A certificate for [pair] that nobody vouches for. It never runs out: what counts is the key in it. */
fun selfSigned(pair: KeyPair, name: String): X509Certificate {
    fun der(tag: Int, vararg parts: ByteArray): ByteArray {
        val size = parts.sumOf { it.size }
        val length = when {
            size < 0x80 -> byteArrayOf(size.toByte())
            size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }
        return parts.fold(byteArrayOf(tag.toByte()) + length) { all, part -> all + part }
    }
    val sequence = 0x30
    fun oid(hex: String) = der(0x06, hex.fromHex())
    val isRsa = pair.public.algorithm == "RSA"
    val algorithm = if (isRsa) der(sequence, oid("2a864886f70d01010b"), der(0x05)) else der(sequence, oid("2a8648ce3d040302"))
    val who = der(sequence, der(0x31, der(sequence, oid("550403"), der(0x0C, name.encodeToByteArray()))))
    val validity = der(sequence, der(0x17, "200101000000Z".encodeToByteArray()), der(0x18, "99991231235959Z".encodeToByteArray()))
    val yes = der(0x01, byteArrayOf(-1))
    val limits = der(sequence, oid("551d13"), yes, der(0x04, der(sequence)))
    val usage = der(sequence, oid("551d0f"), yes, der(0x04, der(0x03, byteArrayOf(7, 0x80.toByte()))))
    val body = der(
        sequence,
        der(0xA0, der(0x02, byteArrayOf(2))),
        der(0x02, BigInteger(63, SecureRandom()).add(BigInteger.ONE).toByteArray()),
        algorithm, who, validity, who, pair.public.encoded,
        der(0xA3, der(sequence, limits, usage)),
    )
    val signature = Signature.getInstance(if (isRsa) "SHA256withRSA" else "SHA256withECDSA").run {
        initSign(pair.private)
        update(body)
        sign()
    }
    return readCertificate(der(sequence, body, algorithm, der(0x03, byteArrayOf(0), signature)))
}
