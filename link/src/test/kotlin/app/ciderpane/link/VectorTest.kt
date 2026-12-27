package app.ciderpane.link

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The code against the files that the document comes with. */
class VectorTest {
    private fun read(name: String) = Json.parseToJsonElement(File(System.getProperty("vectors"), name).readText())
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    private fun decode(hex: String): Message? {
        val bytes = hex.fromHex()
        val size = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt()
        val kind = bytes[4].toInt()
        if (size > Wire.limit(kind)) throw BadMessage("too long")
        return Wire.decode(kind, bytes.copyOfRange(5, bytes.size).also { assertEquals(size, it.size) })
    }

    /** What the message says, in the document's words. */
    private fun fields(message: Message): JsonObject = when (message) {
        is Message.Picture -> buildJsonObject { put("stream", message.stream); put("sequence", message.sequence); put("timeUs", message.timeUs); put("keyframe", message.isKeyframe); put("data", message.data.toHex()) }
        is Message.Sound -> buildJsonObject { put("timeUs", message.timeUs); put("data", message.data.toHex()) }
        is Message.Touch -> buildJsonObject { put("stream", message.stream); put("finger", message.finger); put("phase", message.phase.name.lowercase()); put("x", message.x); put("y", message.y); put("pressure", message.pressure) }
        is Message.Pointer -> buildJsonObject { put("stream", message.stream); put("relative", message.isRelative); put("buttons", message.buttons); put("x", message.x); put("y", message.y) }
        is Message.Cursor -> buildJsonObject {
            put("stream", message.stream); put("visible", message.isVisible)
            message.x?.let { put("x", it) }; message.y?.let { put("y", it) }
            message.shape?.let { put("width", it.width); put("height", it.height); put("hotX", it.hotX); put("hotY", it.hotY); put("scale", it.scale); put("rgba", it.rgba.toHex()) }
        }
        is Message.Scroll -> buildJsonObject { put("stream", message.stream); put("x", message.x); put("y", message.y); put("dx", message.dx); put("dy", message.dy) }
        is Message.Key -> buildJsonObject { put("usage", message.usage); put("down", message.isDown); put("modifiers", message.modifiers) }
        is Message.Text -> buildJsonObject { put("text", message.text) }
        is Message.Clipboard -> buildJsonObject { put("text", message.text) }
        is Message.FilePart -> buildJsonObject { put("id", message.id); put("data", message.data.toHex()) }
        is Message.Ping -> buildJsonObject { put("answer", message.isAnswer); put("time", message.time) }
        Message.Close, Message.Keyframe -> JsonObject(emptyMap())
        else -> Json.parseToJsonElement(Wire.encode(message).decodeToString(5, Wire.encode(message).size)).jsonObject
    }

    @Test
    fun `every message reads and writes as the document says`() {
        val all = read("messages.json").jsonObject
        val seen = HashSet<Int>()
        for (vector in all.getValue("good").jsonArray.map { it.jsonObject }) {
            val name = vector.text("name")
            val message = decode(vector.text("hex"))!!
            seen += Wire.kindOf(message)
            val expected = vector.getValue("fields").jsonObject
            val said = fields(message)
            for ((key, value) in expected) if (key != "something") assertEquals(value, said[key], "$name: $key")
            // JSON may be written in another order, everything else is the same to the byte.
            if (vector.getValue("hex") != JsonPrimitive(Wire.encode(message).toHex())) assertTrue(Wire.kindOf(message) in listOf(1, 2, 3, 4, 6, 15, 18, 21, 23), name)
            assertEquals(said, fields(decode(Wire.encode(message).toHex())!!), name)
        }
        assertEquals(22, seen.size, "a message without a vector")
        for (vector in all.getValue("skipped").jsonArray) assertNull(decode(vector.jsonObject.text("hex")))
        for (vector in all.getValue("bad").jsonArray) assertFailsWith<BadMessage>(vector.jsonObject.text("name")) { decode(vector.jsonObject.text("hex")) }
    }

    @Test
    fun `pairing gives the document's digits`() {
        for (vector in read("pairing.json").jsonArray.map { it.jsonObject }) {
            val x = vector.text("viewerNumber").fromHex()
            assertEquals(vector.text("commitment"), Pairing.commitment(x).toHex())
            assertEquals(vector.text("digits"), Pairing.digits(vector.text("viewer"), vector.text("host"), x, vector.text("hostNumber").fromHex()))
        }
    }

    @Test
    fun `pairing with a secret gives the document's proofs`() {
        fun fixed(bytes: ByteArray) = object : java.security.SecureRandom() {
            override fun nextBytes(into: ByteArray) { bytes.copyInto(into) }
        }
        for (vector in read("secret-pairing.json").jsonArray.map { it.jsonObject }) {
            val prover = vector.text("prover").fromHex()
            val holder = vector.text("holder").fromHex()
            val secret = "ciderpane ${vector.text("method")} 1${vector.text("secret")}".encodeToByteArray()
            val first = Spake2(true, prover, holder, secret, fixed(vector.text("proverRandom").fromHex()))
            val second = Spake2(false, holder, prover, secret, fixed(vector.text("holderRandom").fromHex()))
            assertEquals(vector.text("prove"), first.message.toHex())
            assertEquals(vector.text("answer"), second.message.toHex())
            assertEquals(vector.text("confirm"), SecretPairing.proof(second.key(first.message), isProver = true).toHex())
            assertEquals(vector.text("allowed"), SecretPairing.proof(first.key(second.message), isProver = false).toHex())
        }
    }

    @Test
    fun `an id is the hash of the key in the certificate`() {
        val vector = read("identity.json").jsonObject
        assertEquals(vector.text("id"), readCertificate(vector.text("certificate").fromHex()).publicKey.id)
        val made = Identity.create()
        made.certificate.verify(made.certificate.publicKey)
        assertEquals(made.id, Identity.fromBytes(made.toBytes()).id)
    }
}
