package app.ciderpane.link

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.Provider
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import org.conscrypt.Conscrypt

/** The device at this address isn't the one that was paired. */
class WrongDevice : IOException("another device answered")

/** An encrypted connection where both sides have proved which key they hold. Reading blocks; sending doesn't. */
class Connection private constructor(private val plain: Socket, private val secure: SSLSocket, /** Where the other end is. */ val address: Address) : Closeable {
    /** Who is at the other end. */
    val peer: String = secure.session.peerCertificates.first().publicKey.id

    /** How the two agreed on this connection's keys, which are new each time, or null when the system doesn't tell. */
    val keyExchange: String? = if (Conscrypt.isConscrypt(secure)) Conscrypt.getGroupName(secure) else null

    /** What to write in the log about it. */
    val protection: String get() = "${secure.session.protocol}, ${keyExchange ?: "the system's key exchange"}, ${secure.session.cipherSuite}"
    private val input = DataInputStream(secure.inputStream.buffered(64 shl 10))
    private val isClosed = AtomicBoolean()

    /** Called when pictures had to be left out, because the network can't keep up. The next one that counts is a keyframe. */
    @Volatile
    var onFallingBehind: () -> Unit = {}

    // What waits to be sent. Pictures wait apart, so that everything else gets past them.
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val roomForFiles = lock.newCondition()
    private val urgent = ArrayDeque<ByteArray>()
    private var urgentBytes = 0
    private var sounds = ArrayDeque<ByteArray>()
    private val pictures = ArrayDeque<Pair<Long, Message.Picture>>()
    private var needsKeyframe = false

    /** Whether a picture still waits to be sent. */
    val isBehind: Boolean get() = lock.withLock { pictures.isNotEmpty() }

    /** Files go out between the pictures, and never pile up here. */
    private val files = ArrayDeque<ByteArray>()
    private var wasPicture = false
    private var isEnding = false

    init {
        thread(name = "link out", isDaemon = true) { write() }
    }

    fun send(message: Message) {
        var fellBehind = false
        lock.withLock {
            if (isEnding) return
            when (message) {
                is Message.Picture -> {
                    if (message.isKeyframe) {
                        pictures.clear()
                        needsKeyframe = false
                    }
                    if (needsKeyframe) return
                    val now = System.nanoTime()
                    if (pictures.isNotEmpty() && now - pictures.first().first > PATIENCE_NS) {
                        pictures.clear()
                        needsKeyframe = true
                        fellBehind = true
                    } else {
                        pictures += now to message
                    }
                }
                is Message.Sound -> {
                    if (sounds.size >= MOST_SOUNDS) sounds.removeFirst()
                    sounds += Wire.encode(message)
                }
                else -> {
                    val bytes = Wire.encode(message)
                    urgent += bytes
                    urgentBytes += bytes.size
                    if (urgentBytes > MOST_URGENT_BYTES) close()
                }
            }
            changed.signal()
        }
        if (fellBehind) onFallingBehind()
    }

    /** For what belongs to files, in order. Waits while enough is on its way already. */
    internal fun sendWithFiles(message: Message) {
        val bytes = Wire.encode(message)
        lock.withLock {
            while (files.size >= MOST_FILE_PARTS && !isEnding) roomForFiles.await()
            if (isEnding) throw IOException("the connection has ended")
            files += bytes
            changed.signal()
        }
    }

    /** What to send next. Under [lock]. */
    private fun next(): ByteArray? {
        urgent.removeFirstOrNull()?.let {
            urgentBytes -= it.size
            return it
        }
        sounds.removeFirstOrNull()?.let { return it }
        if (files.isNotEmpty() && (wasPicture || pictures.isEmpty())) {
            wasPicture = false
            return files.removeFirst().also { roomForFiles.signalAll() }
        }
        wasPicture = true
        return pictures.removeFirstOrNull()?.let { Wire.encode(it.second) }
    }

    private fun write() {
        try {
            val output = BufferedOutputStream(secure.outputStream, 16 shl 10)
            while (true) {
                val next = lock.withLock {
                    var next = next()
                    while (next == null) {
                        output.flushUnlocked(lock)
                        next = next()
                        if (next != null) break
                        if (isEnding) {
                            // Closing now could throw away what the other side hasn't read yet. [end] closes a moment later.
                            if (!isClosed.get()) plain.shutdownOutput()
                            return
                        }
                        changed.await()
                        next = next()
                    }
                    next
                }
                output.write(next)
            }
        } catch (_: IOException) {
            // The reader finds out too, and says so.
            close()
        }
    }

    /** Flushes without holding up whoever wants to send meanwhile. */
    private fun BufferedOutputStream.flushUnlocked(lock: ReentrantLock) {
        lock.unlock()
        try {
            flush()
        } finally {
            lock.lock()
        }
    }

    /** The next message this version knows. Throws when the connection ends, or stays silent for [setPatience]. */
    fun receive(): Message {
        while (true) {
            val size = Integer.reverseBytes(input.readInt())
            val kind = input.readUnsignedByte()
            if (size !in 0..Wire.limit(kind)) throw BadMessage("kind $kind with $size bytes")
            val body = ByteArray(size)
            input.readFully(body)
            Wire.decode(kind, body)?.let { return it }
        }
    }

    fun setPatience(milliseconds: Int) {
        plain.soTimeout = milliseconds
        secure.soTimeout = milliseconds
    }

    /** Sends what still waits, and then ends. */
    fun end(last: Message? = null) {
        if (last != null) send(last)
        lock.withLock {
            isEnding = true
            pictures.clear()
            sounds.clear()
            files.clear()
            roomForFiles.signalAll()
            changed.signal()
        }
        // A peer that has stopped reading doesn't get to keep the connection.
        thread(name = "link end", isDaemon = true) {
            Thread.sleep(1000)
            close()
        }
    }

    override fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        lock.withLock {
            isEnding = true
            urgent.clear()
            sounds.clear()
            pictures.clear()
            files.clear()
            roomForFiles.signalAll()
            changed.signal()
        }
        // Closing the outer one can wait for a write that is stuck.
        runCatching { plain.close() }
    }

    companion object {
        private const val PATIENCE_NS = 150_000_000L
        private const val MOST_SOUNDS = 10
        private const val MOST_FILE_PARTS = 4
        private const val MOST_URGENT_BYTES = 16 shl 20
        private const val CONNECT_MS = 10_000
        private const val HANDSHAKE_MS = 8_000

        /** Small, so that pictures wait here, where old ones can be left out, and not inside the system. */
        private const val SEND_BUFFER = 128 shl 10

        /**
         * What encrypts. Its key exchange, X25519MLKEM768, needs both X25519 and ML-KEM to be broken before anyone can read
         * what was recorded, so a later quantum computer is not enough. With a device that doesn't know it yet, it is X25519
         * alone. TLS makes sure that nobody in between can bring that about.
         */
        private val tls: Provider? by lazy { runCatching { Conscrypt.newProvider() }.getOrNull() }

        /** Connects to [address]. With an [expected] device, any other is refused before a word is said. */
        fun open(address: Address, identity: Identity, expected: String?, plain: Socket = Socket(), tls: Provider? = this.tls): Connection {
            try {
                plain.connect(InetSocketAddress(address.host, address.port), CONNECT_MS)
                return secure(plain, identity, isClient = true, address, expected, tls)
            } catch (failure: Throwable) {
                plain.close()
                throw failure
            }
        }

        fun accept(plain: Socket, identity: Identity, tls: Provider? = this.tls): Connection = try {
            secure(plain, identity, isClient = false, Address(plain.inetAddress.hostAddress ?: "", plain.port), null, tls)
        } catch (failure: Throwable) {
            plain.close()
            throw failure
        }

        private fun secure(plain: Socket, identity: Identity, isClient: Boolean, address: Address, expected: String?, tls: Provider?): Connection {
            plain.tcpNoDelay = true
            plain.keepAlive = true
            plain.sendBufferSize = SEND_BUFFER
            plain.soTimeout = HANDSHAKE_MS
            val trust = OnlyThe(expected)
            // One for each connection, so that nothing is ever taken over from an earlier one.
            val context = (if (tls != null) SSLContext.getInstance("TLSv1.3", tls) else SSLContext.getInstance("TLSv1.3")).apply { init(arrayOf(Shows(identity)), arrayOf(trust), null) }
            val secure = context.socketFactory.createSocket(plain, address.host, address.port, true) as SSLSocket
            secure.useClientMode = isClient
            secure.enabledProtocols = arrayOf("TLSv1.3")
            if (!isClient) secure.needClientAuth = true
            try {
                secure.startHandshake()
                // A server hears of a refused certificate only when it reads.
                return Connection(plain, secure, address).also { if (expected != null && it.peer != expected) throw WrongDevice() }
            } catch (failure: IOException) {
                throw if (trust.refused) WrongDevice() else failure
            }
        }
    }

    private class Shows(private val identity: Identity) : X509ExtendedKeyManager() {
        override fun getCertificateChain(alias: String?) = arrayOf(identity.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = identity.key
        override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = NAME
        override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?) = NAME
        override fun chooseEngineClientAlias(types: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?) = NAME
        override fun chooseEngineServerAlias(type: String?, issuers: Array<Principal>?, engine: SSLEngine?) = NAME
        override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf(NAME)
        override fun getServerAliases(type: String?, issuers: Array<Principal>?) = arrayOf(NAME)

        private companion object {
            const val NAME = "ciderpane"
        }
    }

    /** No authority vouches for a device: its key is compared with the one from pairing, or by the person pairing. */
    private class OnlyThe(private val expected: String?) : X509ExtendedTrustManager() {
        @Volatile
        var refused = false

        private fun check(chain: Array<X509Certificate>?) {
            val key = chain?.firstOrNull()?.publicKey ?: throw CertificateException("no certificate")
            if (expected != null && key.id != expected) {
                refused = true
                throw CertificateException("another device")
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = check(chain)
        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?, socket: Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?, socket: Socket?) = check(chain)
        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?, engine: SSLEngine?) = check(chain)
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?, engine: SSLEngine?) = check(chain)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
