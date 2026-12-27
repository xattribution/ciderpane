package app.ciderpane.link

import java.nio.ByteBuffer
import java.security.SecureRandom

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

/** Why pairing didn't happen. */
class PairingFailed(val why: Why) : Exception(why.name) {
    enum class Why { NotOpen, Busy, Declined, Tampered }
}
