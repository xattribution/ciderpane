package app.ciderpane.link

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over edwards25519, exactly as BoringSSL does it, which is what Android's own pairing speaks. Both sides know
 * a short code. They end up with the same key, and someone listening or guessing learns nothing but whether one guess was right.
 */
class Spake2(private val isAlice: Boolean, private val ownName: ByteArray, private val otherName: ByteArray, password: ByteArray, random: SecureRandom = SecureRandom()) {
    private val passwordHash = sha512(password)

    /** The lowest three bits are cleared by adding the order, which takes any small part of [M] and [N] away. */
    private val passwordScalar = run {
        var scalar = fromLittleEndian(passwordHash).mod(ORDER)
        for (bit in 0..2) if (scalar.testBit(bit)) scalar = scalar.add(ORDER.shiftLeft(bit))
        scalar
    }
    private val secret = fromLittleEndian(ByteArray(64).also(random::nextBytes)).mod(ORDER).shiftLeft(3)

    /** What the other side has to get. */
    val message: ByteArray = (BASE * secret + (if (isAlice) M else N) * passwordScalar).encode()

    /** The 64 byte key, or an exception when [other] isn't a message at all. */
    fun key(other: ByteArray): ByteArray {
        val theirs = Point.decode(other) ?: throw IllegalArgumentException("not a point")
        val shared = (theirs + (if (isAlice) N else M).negate() * passwordScalar) * secret
        val parts = if (isAlice) listOf(ownName, otherName, message, other) else listOf(otherName, ownName, other, message)
        val hash = MessageDigest.getInstance("SHA-512")
        for (part in parts + listOf(shared.encode(), passwordHash)) {
            hash.update(ByteArray(8) { (part.size.toLong() ushr (8 * it)).toByte() })
            hash.update(part)
        }
        return hash.digest()
    }

    /** A point as X/Z, Y/Z, with T = XY/Z. */
    internal class Point(private val x: BigInteger, private val y: BigInteger, private val z: BigInteger, private val t: BigInteger) {
        operator fun plus(other: Point): Point {
            val a = (y - x) * (other.y - other.x) % P
            val b = (y + x) * (other.y + other.x) % P
            val c = t * TWO_D % P * other.t % P
            val d = z.shiftLeft(1) * other.z % P
            val e = b - a
            val f = d - c
            val g = d + c
            val h = b + a
            return Point((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
        }

        operator fun times(scalar: BigInteger): Point {
            var sum = ZERO
            for (bit in scalar.bitLength() - 1 downTo 0) {
                sum += sum
                if (scalar.testBit(bit)) sum += this
            }
            return sum
        }

        fun negate() = Point(x.negate().mod(P), y, z, t.negate().mod(P))

        fun encode(): ByteArray {
            val inverse = z.modInverse(P)
            val bytes = toLittleEndian((y * inverse).mod(P))
            if ((x * inverse).mod(P).testBit(0)) bytes[31] = (bytes[31].toInt() or 0x80).toByte()
            return bytes
        }

        companion object {
            val ZERO = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

            fun decode(bytes: ByteArray): Point? {
                if (bytes.size != 32) return null
                val isOdd = bytes[31].toInt() and 0x80 != 0
                val y = fromLittleEndian(bytes.copyOf().also { it[31] = (it[31].toInt() and 0x7F).toByte() })
                if (y >= P) return null
                val y2 = (y * y).mod(P)
                val square = ((y2 - BigInteger.ONE) * (D * y2 + BigInteger.ONE).modInverse(P)).mod(P)
                var x = square.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
                if ((x * x).mod(P) != square) x = (x * ROOT_OF_MINUS_ONE).mod(P)
                if ((x * x).mod(P) != square) return null
                if (x.testBit(0) != isOdd) x = x.negate().mod(P)
                return Point(x, y, BigInteger.ONE, (x * y).mod(P))
            }
        }
    }

    internal companion object {
        private val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        private val ORDER: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        private val D: BigInteger = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val TWO_D: BigInteger = D.shiftLeft(1).mod(P)
        private val ROOT_OF_MINUS_ONE: BigInteger = BigInteger.valueOf(2).modPow((P - BigInteger.ONE).shiftRight(2), P)
        private val BASE = Point.decode(ByteArray(32) { if (it == 0) 0x58 else 0x66 })!!

        /** BoringSSL's points: the first hash of the seed, hashed again and again, that is a point. Nobody knows their logarithm. */
        val M = pointFrom("edwards25519 point generation seed (M)")
        val N = pointFrom("edwards25519 point generation seed (N)")

        private fun pointFrom(seed: String): Point {
            var hash = seed.encodeToByteArray()
            while (true) {
                hash = MessageDigest.getInstance("SHA-256").digest(hash)
                Point.decode(hash)?.let { return it }
            }
        }

        private fun sha512(bytes: ByteArray) = MessageDigest.getInstance("SHA-512").digest(bytes)
        private fun fromLittleEndian(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())
        private fun toLittleEndian(number: BigInteger): ByteArray {
            val bytes = number.toByteArray()
            return ByteArray(32) { bytes.getOrElse(bytes.size - 1 - it) { 0 } }
        }
    }
}
