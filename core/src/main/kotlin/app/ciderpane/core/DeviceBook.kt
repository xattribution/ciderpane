package app.ciderpane.core

import app.ciderpane.link.Address
import app.ciderpane.link.nearestFirst
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

@Serializable
enum class Kind(val usualPort: Int, /** In a sentence. */ val noun: String, /** In the link's own words. */ val word: String) {
    @SerialName("mac") Mac(5900, "Mac", "mac"),
    @SerialName("phone") Phone(47665, "phone", "phone"),
    @SerialName("pc") Pc(47665, "PC", "pc"),
    @SerialName("tv") Tv(47665, "TV", "tv");

    /** Whether it runs Ciderpane itself, and so speaks the link. */
    val isLinked get() = this != Mac

    companion object {
        fun of(word: String) = entries.find { it.word == word } ?: Phone
    }
}

/** A Mac, phone, PC or TV that is saved. */
@Serializable
data class Device(
    val id: String = UUID.randomUUID().toString(),
    val kind: Kind = Kind.Mac,
    val name: String,
    /** Everywhere it can be found, nearest first. */
    val addresses: List<Address>,
    val username: String = "",
    /** The password as [SecretBox] sealed it, or null when the user types it each time. */
    val sealedPassword: String? = null,
    /** Set once this Mac proved who it is. From then on anything weaker is refused, at every address, before the password is sent. */
    val hasProvedItself: Boolean = false,
    /** Who a device with Ciderpane is: the hash of its key, from pairing. An address is only a place to look for it. */
    val key: String? = null,
    /** Where such a device last said it can be found, beside the [addresses] the user knows of. */
    val learned: List<Address> = emptyList(),
    /** The most pictures a second that the user wants from it, or null for as many as there are. */
    val mostFps: Int? = null,
) {
    /** What to ask for on a screen that can show [most] pictures a second. */
    fun fps(most: Int) = minOf(most, mostFps ?: most)

    /** This device as filled in on a form, with what was typed for its [addresses]. */
    fun filledIn(name: String, addresses: List<String>, username: String): Device {
        val read = addresses.mapNotNull { Address.parse(it, kind.usualPort) }
        return copy(name = name.trim().ifEmpty { read.firstOrNull()?.host.orEmpty() }, addresses = read.nearestFirst(), username = username.trim())
    }
}

/** What can be picked for [Device.mostFps]. */
val FramerateChoices: List<Pair<Int?, String>> = listOf(null to "Highest", 60 to "60", 30 to "30")

/** Encrypts secrets with a key that only this user on this device can use. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray

    fun open(sealed: ByteArray): ByteArray
}

/** The saved devices, kept in one file. Passwords are in it only sealed. */
class DeviceBook(private val file: File, private val secrets: SecretBox) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _devices = MutableStateFlow(load())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    /** Adds [device], or replaces the one with its id. A null [password] forgets the saved one. */
    fun save(device: Device, password: String?) = put(device.copy(sealedPassword = password?.let(::seal)))

    fun markProved(id: String) {
        val device = _devices.value.find { it.id == id } ?: return
        if (!device.hasProvedItself) put(device.copy(hasProvedItself = true))
    }

    /** Keeps where the device says it can be found from now on. */
    fun learn(id: String, addresses: List<Address>) {
        val device = _devices.value.find { it.id == id } ?: return
        if (addresses.isNotEmpty() && device.learned != addresses) put(device.copy(learned = addresses))
    }

    /** Adds a device that was just paired. One that was here before keeps its name and addresses. */
    fun addPaired(device: Device): Device {
        val before = _devices.value.find { it.key == device.key }
        return (before?.copy(kind = device.kind, addresses = (device.addresses + before.addresses).distinct().nearestFirst()) ?: device).also(::put)
    }

    @Synchronized
    fun remove(id: String) = store(_devices.value.filterNot { it.id == id })

    /** The saved password, or null when there is none or this device can no longer open it. */
    fun password(device: Device): String? = device.sealedPassword?.let { sealed ->
        runCatching { secrets.open(Base64.getDecoder().decode(sealed)).decodeToString() }.getOrNull()
    }

    private fun seal(password: String) = Base64.getEncoder().encodeToString(secrets.seal(password.encodeToByteArray()))

    @Synchronized
    private fun put(device: Device) {
        val devices = _devices.value
        store(if (devices.any { it.id == device.id }) devices.map { if (it.id == device.id) device else it } else devices + device)
    }

    private fun load(): List<Device> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromJsonElement<List<Device>>(upToDate(json.parseToJsonElement(file.readText()).jsonArray)) }.getOrElse {
            // Keep a damaged file instead of writing over it with an empty list.
            file.copyTo(File(file.path + ".damaged"), overwrite = true)
            emptyList()
        }
    }

    /** Up to version 1.1 every device was a Mac with one address, as "host" and "port". */
    private fun upToDate(devices: JsonArray) = JsonArray(devices.map { it.jsonObject }.map { device ->
        val host = device["host"]
        if (host == null || "addresses" in device) return@map device
        val address = buildJsonObject { put("host", host); put("port", device["port"] ?: JsonPrimitive(Kind.Mac.usualPort)) }
        JsonObject(device + ("addresses" to buildJsonArray { add(address) }))
    })

    /** Written beside the old file and then moved over it, so a crash never leaves half a file. */
    private fun store(devices: List<Device>) {
        file.absoluteFile.parentFile.mkdirs()
        val next = File(file.path + ".new")
        next.writeText(json.encodeToString(devices))
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        _devices.value = devices
    }
}
