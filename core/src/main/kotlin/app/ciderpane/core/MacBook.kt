package app.ciderpane.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val USUAL_PORT = 5900

@Serializable
data class Mac(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = USUAL_PORT,
    val username: String,
    /** The password as [SecretBox] sealed it, or null when the user types it each time. */
    val sealedPassword: String? = null,
    /** Set once this Mac proved who it is. From then on anything weaker is refused before the password is sent. */
    val hasProvedItself: Boolean = false,
) {
    /** As people type it: with the port only when it isn't the usual one. */
    val address: String get() = if (port == USUAL_PORT) host else "$host:$port"

    /** This Mac as filled in on a form. Another address may be another Mac, which has yet to prove itself. */
    fun filledIn(name: String, address: String, username: String): Mac {
        val typed = address.trim()
        // Two or more colons are an IPv6 address, not a port.
        val newPort = typed.substringAfterLast(':', "").takeIf { typed.count { it == ':' } == 1 }?.toIntOrNull()?.takeIf { it in 1..65535 }
        val newHost = if (newPort != null) typed.substringBeforeLast(':') else typed
        return copy(
            name = name.ifBlank { newHost }, host = newHost, port = newPort ?: USUAL_PORT, username = username.trim(),
            hasProvedItself = hasProvedItself && host == newHost && port == (newPort ?: USUAL_PORT),
        )
    }
}

/** Encrypts secrets with a key that only this user on this device can use. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray

    fun open(sealed: ByteArray): ByteArray
}

/** The saved Macs, kept in one file. Passwords are in it only sealed. */
class MacBook(private val file: File, private val secrets: SecretBox) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _macs = MutableStateFlow(load())
    val macs: StateFlow<List<Mac>> = _macs.asStateFlow()

    /** Adds [mac], or replaces the one with its id. A null [password] forgets the saved one. */
    fun save(mac: Mac, password: String?) = put(mac.copy(sealedPassword = password?.let(::seal)))

    fun markProved(id: String) {
        val mac = _macs.value.find { it.id == id } ?: return
        if (!mac.hasProvedItself) put(mac.copy(hasProvedItself = true))
    }

    @Synchronized
    fun remove(id: String) = store(_macs.value.filterNot { it.id == id })

    /** The saved password, or null when there is none or this device can no longer open it. */
    fun password(mac: Mac): String? = mac.sealedPassword?.let { sealed ->
        runCatching { secrets.open(Base64.getDecoder().decode(sealed)).decodeToString() }.getOrNull()
    }

    private fun seal(password: String) = Base64.getEncoder().encodeToString(secrets.seal(password.encodeToByteArray()))

    @Synchronized
    private fun put(mac: Mac) {
        val macs = _macs.value
        store(if (macs.any { it.id == mac.id }) macs.map { if (it.id == mac.id) mac else it } else macs + mac)
    }

    private fun load(): List<Mac> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<Mac>>(file.readText()) }.getOrElse {
            // Keep a damaged file instead of writing over it with an empty list.
            file.copyTo(File(file.path + ".damaged"), overwrite = true)
            emptyList()
        }
    }

    /** Written beside the old file and then moved over it, so a crash never leaves half a file. */
    private fun store(macs: List<Mac>) {
        file.absoluteFile.parentFile.mkdirs()
        val next = File(file.path + ".new")
        next.writeText(json.encodeToString(macs))
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        _macs.value = macs
    }
}
