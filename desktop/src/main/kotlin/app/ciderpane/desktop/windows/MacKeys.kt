package app.ciderpane.desktop.windows

/** Which Mac key a Windows key stands for. */
object MacKeys {
    const val COMMAND = 0xffeb
    const val CONTROL = 0xffe3
    const val OPTION = 0xffe7
    const val SHIFT = 0xffe1

    private const val VK_RETURN = 0x0D
    private const val NUMPAD_ENTER = 0xff8d

    private val special = mapOf(
        0x08 to 0xff08, // Backspace
        0x09 to 0xff09, // Tab
        VK_RETURN to 0xff0d,
        0x1B to 0xff1b, // Escape
        0x20 to 0x20, // Space
        0x21 to 0xff55, // Page Up
        0x22 to 0xff56, // Page Down
        0x23 to 0xff57, // End
        0x24 to 0xff50, // Home
        0x25 to 0xff51, // Left
        0x26 to 0xff52, // Up
        0x27 to 0xff53, // Right
        0x28 to 0xff54, // Down
        0x2E to 0xffff, // Delete
        0x10 to SHIFT, 0xA0 to SHIFT, 0xA1 to 0xffe2,
    ) + (0..11).associate { 0x70 + it to 0xffbe + it } // F1 to F12

    /**
     * The Mac key for [vk], or null when it types a character.
     *
     * With [ctrlIsCommand], shortcuts keep their Windows place: Ctrl+C copies. The Windows key is
     * then the Mac's Control. Without it each key is its own namesake, and the Windows key is Command.
     */
    fun keysym(vk: Int, isExtended: Boolean, ctrlIsCommand: Boolean): Int? = when (vk) {
        0x11, 0xA2, 0xA3 -> if (ctrlIsCommand) COMMAND else CONTROL
        0x5B, 0x5C -> if (ctrlIsCommand) CONTROL else COMMAND
        0x12, 0xA4, 0xA5 -> OPTION
        VK_RETURN -> if (isExtended) NUMPAD_ENTER else special[vk]
        else -> special[vk]
    }

    fun ofCharacter(character: Char): Int? = when (character.code) {
        in 0x20..0x7e, in 0xa0..0xff -> character.code
        in 0..0x1f, in 0x7f..0x9f -> null
        else -> 0x0100_0000 or character.code
    }

    fun isShortcutModifier(keysym: Int) = keysym == COMMAND || keysym == CONTROL || keysym == OPTION

    /** Keys that always stay with Windows: Caps, Num and Scroll Lock, Print Screen, and the media keys. */
    fun staysWithWindows(vk: Int) = vk == 0x14 || vk == 0x90 || vk == 0x91 || vk == 0x2C || vk in 0xA6..0xB7
}
