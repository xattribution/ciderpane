package app.ciderpane.desktop.windows

import app.ciderpane.core.SecretBox
import com.sun.jna.platform.win32.Crypt32Util

/** Encrypts with this Windows user's own key. Another user, or the file on another PC, can't open it. */
object WindowsSecrets : SecretBox {
    override fun seal(plain: ByteArray): ByteArray = Crypt32Util.cryptProtectData(plain)

    override fun open(sealed: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(sealed)
}
