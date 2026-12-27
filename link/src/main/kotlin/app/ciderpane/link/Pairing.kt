package app.ciderpane.link

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The six digits both screens show. */
object Pairing {
    fun number(): ByteArray = ByteArray(32).also(SecureRandom()::nextBytes)

    /** Sent before the other number is known, so that nobody in between can search for one that gives the same digits. */
    fun commitment(number: ByteArray): ByteArray = sha256("ciderpane commit 1".encodeToByteArray(), number)

    fun digits(viewer: String, host: String, viewerNumber: ByteArray, hostNumber: ByteArray): String {
        val hash = sha256("ciderpane digits 1".encodeToByteArray(), viewer.fromHex(), host.fromHex(), viewerNumber, hostNumber)
        return "%06d".format(java.lang.Long.remainderUnsigned(ByteBuffer.wrap(hash).getLong(), 1_000_000))
    }
}

/** Why pairing didn't happen. With [Why.Wrong], there are [left] more tries. */
class PairingFailed(val why: Why, val left: Int = 0) : Exception(why.name) {
    enum class Why { NotOpen, Busy, Declined, Tampered, Wrong, Locked }
}

/**
 * Pairing with a secret that both people, or one person at two devices, know: one side proves to know it, the other holds
 * it. Neither tells the other what it knows, someone in between can't pass it on, and each exchange allows one guess.
 */
internal class SecretPairing(private val own: String, private val other: String, private val send: (Message.Pair) -> Unit, private val next: () -> Message.Pair) {
    private val Message.Pair.Method.prefix get() = if (this == Message.Pair.Method.Pin) "ciderpane pin 1" else "ciderpane code 1"

    private fun spake(isProver: Boolean, method: Message.Pair.Method, secret: String) =
        Spake2(isProver, own.fromHex(), other.fromHex(), (method.prefix + secret).encodeToByteArray())

    private fun Spake2.keyFrom(message: Message.Pair): ByteArray =
        runCatching { key(message.number!!.fromHex()) }.getOrElse { throw PairingFailed(PairingFailed.Why.Tampered) }

    private fun isRight(given: String?, expected: ByteArray) = runCatching { MessageDigest.isEqual(given!!.fromHex(), expected) }.getOrDefault(false)

    /** Proves to know [secret]. Throws [PairingFailed]. Afterwards this side saves the other, and then sends [Message.Pair.Step.Allowed]. */
    fun prove(method: Message.Pair.Method, secret: String) {
        val spake = spake(isProver = true, method, secret)
        send(Message.Pair(Message.Pair.Step.Prove, spake.message.toHex(), method))
        val key = spake.keyFrom(next().alsoCheck(Message.Pair.Step.Answer))
        send(Message.Pair(Message.Pair.Step.Confirm, proof(key, isProver = true).toHex()))
        val end = next().alsoCheck(Message.Pair.Step.Allowed)
        if (!isRight(end.number, proof(key, isProver = false))) throw PairingFailed(PairingFailed.Why.Tampered)
    }

    private fun Message.Pair.alsoCheck(expected: Message.Pair.Step) = also {
        when (step) {
            expected -> Unit
            Message.Pair.Step.Wrong -> throw PairingFailed(PairingFailed.Why.Wrong, left ?: 0)
            Message.Pair.Step.Locked -> throw PairingFailed(PairingFailed.Why.Locked)
            Message.Pair.Step.Closed -> throw PairingFailed(PairingFailed.Why.NotOpen)
            else -> throw PairingFailed(PairingFailed.Why.Tampered)
        }
    }

    /** Checks whether the other side knows what [first] says it knows. [allow] saves it. False when it doesn't. */
    fun hold(first: Message.Pair, pin: PinBook?, code: String?, allow: () -> Unit): Boolean {
        val method = first.method ?: throw BadMessage("nothing to prove")
        val secret = if (method == Message.Pair.Method.Code) code else pin?.takeForTry()
        if (secret == null) {
            send(Message.Pair(if (method == Message.Pair.Method.Pin && pin?.state?.value == PinBook.State.Locked) Message.Pair.Step.Locked else Message.Pair.Step.Closed))
            return false
        }
        val spake = spake(isProver = false, method, secret)
        val key = spake.keyFrom(first)
        send(Message.Pair(Message.Pair.Step.Answer, spake.message.toHex()))
        // The prover shows first that it has the same key. The other way around, it could go away after a wrong guess and look like an accident.
        val confirm = next()
        if (confirm.step != Message.Pair.Step.Confirm) throw BadMessage("expected ${Message.Pair.Step.Confirm}")
        if (!isRight(confirm.number, proof(key, isProver = true))) {
            send(Message.Pair(Message.Pair.Step.Wrong, left = if (method == Message.Pair.Method.Pin) pin?.triesLeft else null))
            return false
        }
        if (method == Message.Pair.Method.Pin) pin?.wasRight()
        allow()
        send(Message.Pair(Message.Pair.Step.Allowed, proof(key, isProver = false).toHex()))
        return true
    }

    companion object {
        fun proof(key: ByteArray, isProver: Boolean): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal((if (isProver) "ciderpane prover 1" else "ciderpane holder 1").encodeToByteArray())
        }
    }
}

/**
 * This device's own PIN, in one file. Whoever types it on another device is let in, so after [MOST_TRIES] wrong ones in
 * a row nobody is, until the PIN is set again here.
 */
class PinBook(private val file: File, private val seal: (ByteArray) -> ByteArray, private val open: (ByteArray) -> ByteArray) {
    enum class State { Off, On, Locked }

    // One line with the number of tries, then the sealed PIN.
    private var tries = 0
    private var pin: String? = null
    private val _state: MutableStateFlow<State>

    init {
        runCatching {
            val bytes = file.readBytes()
            // Tries that can't be read count as too many.
            tries = bytes[0].toInt().takeIf { it in 0..MOST_TRIES } ?: MOST_TRIES
            pin = open(bytes.copyOfRange(1, bytes.size)).decodeToString()
        }
        _state = MutableStateFlow(now())
    }

    val state: StateFlow<State> = _state.asStateFlow()

    private fun now() = if (pin == null) State.Off else if (tries >= MOST_TRIES) State.Locked else State.On

    internal val triesLeft: Int @Synchronized get() = MOST_TRIES - tries

    /** Sets the PIN, or takes it away. */
    @Synchronized
    fun set(new: String?) {
        require(new == null || isPin(new))
        pin = new
        tries = 0
        store()
    }

    /** The PIN, for one try, which counts from now on: going away in the middle doesn't make it free. */
    @Synchronized
    internal fun takeForTry(): String? {
        if (now() != State.On) return null
        tries++
        store()
        return pin
    }

    @Synchronized
    internal fun wasRight() {
        tries = 0
        store()
    }

    private fun store() {
        val pin = pin
        if (pin == null) {
            file.delete()
        } else {
            file.absoluteFile.parentFile.mkdirs()
            val next = File(file.path + ".new")
            next.writeBytes(byteArrayOf(tries.toByte()) + seal(pin.encodeToByteArray()))
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        _state.value = now()
    }

    companion object {
        const val MOST_TRIES = 5
        val LENGTH = 4..12

        fun isPin(text: String) = text.length in LENGTH && text.all { it in '0'..'9' }

        /** All the same, or counting up or down: what anyone would try first. */
        fun isObvious(pin: String) = pin.zipWithNext { a, b -> b - a }.distinct().singleOrNull()?.let { it in -1..1 } == true
    }
}

/** The code that one device shows and another scans: used once, and short, so that a camera reads it at once. */
object PairingCode {
    private const val PREFIX = "CIDER:"
    private const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /**
     * 70 bits, which is far more than a secret needs that can only be guessed once per connection. With the prefix it
     * fits the smallest QR code, the only size without an inner mark that readers can take for another part of the code.
     */
    private const val LENGTH = 14

    fun create(): String = SecureRandom().let { random -> String(CharArray(LENGTH) { LETTERS[random.nextInt(LETTERS.length)] }) }

    /** What the picture says. Only capital letters, digits and a colon, which take the least room in it. */
    fun text(code: String) = PREFIX + code

    /** The code in [text], or null when that is something else. */
    fun read(text: String): String? = text.removePrefix(PREFIX).takeIf { text.startsWith(PREFIX) && it.length == LENGTH && it.all(LETTERS::contains) }
}
