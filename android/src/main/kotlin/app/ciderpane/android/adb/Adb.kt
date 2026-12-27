package app.ciderpane.android.adb

import androidx.annotation.RequiresApi
import java.security.Signature
import android.annotation.SuppressLint
import android.net.ssl.SSLSockets
import android.util.Base64
import app.ciderpane.link.Identity
import app.ciderpane.link.Spake2
import app.ciderpane.link.selfSigned
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/** The code was wrong, or meant for another pairing. */
class WrongCode : IOException("the pairing code is wrong")

/** Debugging doesn't know this app, and nobody allowed it. */
class NotAllowed : IOException("debugging doesn't know this app")

/** Just enough of Android's debug bridge to talk to this very device's own debugging: a phone's Wireless debugging, or a TV's Network debugging. */
class Adb(private val identity: Identity) {
    /** Makes this phone's debugging know this app, with the six digits it shows. */
    @RequiresApi(31)
    fun pair(port: Int, code: String) = Socket().use { plain ->
        plain.connect(InetSocketAddress(HERE, port), TIMEOUT_MS)
        plain.soTimeout = TIMEOUT_MS
        val socket = secure(plain)
        // The code is tied to this one connection, so nobody can sit in between.
        val password = code.encodeToByteArray() + SSLSockets.exportKeyingMaterial(socket, "adb-label\u0000", null, 64)!!
        val spake = Spake2(isAlice = true, "adb pair client\u0000".encodeToByteArray(), "adb pair server\u0000".encodeToByteArray(), password)
        val input = DataInputStream(socket.inputStream)
        fun send(type: Int, body: ByteArray) = socket.outputStream.write(ByteBuffer.allocate(6 + body.size).put(1).put(type.toByte()).putInt(body.size).put(body).array())
        fun receive(type: Int): ByteArray {
            val version = input.read()
            // It hangs up on a wrong code.
            if (version < 0) throw WrongCode()
            if (version != 1 || input.read() != type) throw IOException("not a pairing answer")
            val size = input.readInt()
            if (size !in 1..PEER_INFO_BYTES * 2) throw IOException("a pairing answer of $size bytes")
            return ByteArray(size).also(input::readFully)
        }
        send(SPAKE, spake.message)
        val key = expand(spake.key(receive(SPAKE)))
        fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteArray(12))) }
        val info = ByteArray(PEER_INFO_BYTES)
        // Type 0, a public key.
        publicKey().encodeToByteArray().copyInto(info, 1)
        send(PEER_INFO, cipher(Cipher.ENCRYPT_MODE).doFinal(info))
        val answer = receive(PEER_INFO)
        try {
            cipher(Cipher.DECRYPT_MODE).doFinal(answer)
        } catch (_: java.security.GeneralSecurityException) {
            throw WrongCode()
        }
        Unit
    }

    /** Whether debugging listens at [port]. */
    fun isOpen(port: Int): Boolean = runCatching { Socket().use { it.connect(InetSocketAddress(HERE, port), 500) } }.isSuccess

    /**
     * Runs [command] as the shell, and returns what it says. Throws when debugging doesn't know this app, unless [asks]:
     * then an older one asks the person, and this waits for the answer.
     */
    fun shell(port: Int, command: String, asks: Boolean = false): String = Socket().use { plain ->
        plain.connect(InetSocketAddress(HERE, port), TIMEOUT_MS)
        plain.soTimeout = TIMEOUT_MS
        plain.outputStream.write(packet(CONNECT, VERSION, MOST_DATA, "host::ciderpane\u0000".encodeToByteArray()))
        val first = DataInputStream(plain.inputStream)
        var answer = read(first)
        val socket: Socket
        val input: DataInputStream
        if (answer.command == START_TLS) {
            plain.outputStream.write(packet(START_TLS, TLS_VERSION, 0))
            socket = secure(plain)
            input = DataInputStream(socket.inputStream.buffered())
            answer = read(input)
        } else {
            socket = plain
            input = first
            if (answer.command == AUTH) {
                plain.outputStream.write(packet(AUTH, SIGNATURE, 0, sign(answer.data)))
                answer = read(first)
            }
            if (answer.command == AUTH && asks) {
                plain.outputStream.write(packet(AUTH, PUBLIC_KEY, 0, publicKey().encodeToByteArray()))
                plain.soTimeout = ASKING_MS
                answer = read(first)
                plain.soTimeout = TIMEOUT_MS
            }
        }
        if (answer.command != CONNECT) throw NotAllowed()
        socket.outputStream.write(packet(OPEN, 1, 0, "shell:$command\u0000".encodeToByteArray()))
        val said = StringBuilder()
        while (true) {
            val packet = read(input)
            when (packet.command) {
                WRITE -> {
                    said.append(packet.data.decodeToString())
                    socket.outputStream.write(packet(OKAY, 1, packet.first))
                }
                CLOSE -> break
            }
        }
        said.toString()
    }

    private fun secure(plain: Socket): SSLSocket {
        val context = SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(Shows(identity)), arrayOf(Anyone), null) }
        return (context.socketFactory.createSocket(plain, HERE.hostAddress, plain.port, true) as SSLSocket).apply {
            enabledProtocols = arrayOf("TLSv1.3")
            startHandshake()
        }
    }

    /** What is signed is taken for a SHA-1 hash, though it is 20 random bytes. */
    private fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(identity.key)
        update(SHA1_PREFIX + token)
        sign()
    }

    private class Packet(val command: Int, val first: Int, val data: ByteArray)

    private fun packet(command: Int, first: Int, second: Int, data: ByteArray = ByteArray(0)): ByteArray =
        ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN).putInt(command).putInt(first).putInt(second)
            .putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv()).put(data).array()

    private fun read(input: DataInputStream): Packet {
        val header = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val size = header.getInt(12)
        if (size !in 0..MOST_DATA) throw IOException("a debugging packet of $size bytes")
        return Packet(header.getInt(0), header.getInt(4), ByteArray(size).also(input::readFully))
    }

    /** The key as Android's debugging stores it: numbers prepared for its own arithmetic. */
    private fun publicKey(): String {
        val key = identity.certificate.publicKey as RSAPublicKey
        val word = BigInteger.ONE.shiftLeft(32)
        val numbers = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        fun put(number: BigInteger) {
            val bytes = number.toByteArray()
            repeat(256) { numbers.put(bytes.getOrElse(bytes.size - 1 - it) { 0 }) }
        }
        numbers.putInt(64).putInt(word.subtract(key.modulus.modInverse(word)).toInt())
        put(key.modulus)
        put(BigInteger.ONE.shiftLeft(4096).mod(key.modulus))
        numbers.putInt(key.publicExponent.toInt())
        return Base64.encodeToString(numbers.array(), Base64.NO_WRAP) + " Ciderpane\u0000"
    }

    private class Shows(private val identity: Identity) : X509KeyManager {
        override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = "ciderpane"
        override fun getCertificateChain(alias: String?) = arrayOf(identity.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = identity.key
        override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf("ciderpane")
        override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?) = null
        override fun getServerAliases(type: String?, issuers: Array<Principal>?) = null
    }

    /** The other end is this same phone, reached without leaving it, and pairing proves the rest. */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object Anyone : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private val HERE: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private const val TIMEOUT_MS = 10_000
        private const val SPAKE = 0
        private const val PEER_INFO = 1
        private const val PEER_INFO_BYTES = 8192
        private const val CONNECT = 0x4e584e43
        private const val START_TLS = 0x534c5453
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val WRITE = 0x45545257
        private const val CLOSE = 0x45534c43
        private const val AUTH = 0x48545541
        private const val SIGNATURE = 2
        private const val PUBLIC_KEY = 3
        private const val ASKING_MS = 60_000
        private const val VERSION = 0x01000001

        /** RFC 8017, 9.2: what PKCS #1 puts before a SHA-1 hash. */
        private val SHA1_PREFIX = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        private const val TLS_VERSION = 0x01000000
        private const val MOST_DATA = 256 * 1024

        /** Android's debugging takes only RSA keys. */
        fun newIdentity(): Identity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return Identity(pair.private, selfSigned(pair, "Ciderpane"))
        }

        /** HKDF with SHA-256, for one block. */
        internal fun expand(secret: ByteArray): ByteArray {
            fun mac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
            return mac(mac(ByteArray(32), secret), "adb pairing_auth aes-128-gcm key".encodeToByteArray() + 1).copyOf(16)
        }
    }
}
