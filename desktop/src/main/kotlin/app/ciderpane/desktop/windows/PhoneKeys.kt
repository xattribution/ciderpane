package app.ciderpane.desktop.windows

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser

/** Which key of a USB keyboard a Windows key is. The phone's own layout then says what it types, as with a keyboard plugged into it. */
object PhoneKeys : KeyMap {
    /** By scan code, from 0x01. */
    private val plain = intArrayOf(
        0x29, 0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x2D, 0x2E, 0x2A, // Escape, 1 to 0, minus, equals, Backspace
        0x2B, 0x14, 0x1A, 0x08, 0x15, 0x17, 0x1C, 0x18, 0x0C, 0x12, 0x13, 0x2F, 0x30, 0x28, // Tab, Q to P, brackets, Enter
        0xE0, 0x04, 0x16, 0x07, 0x09, 0x0A, 0x0B, 0x0D, 0x0E, 0x0F, 0x33, 0x34, 0x35, // Ctrl, A to L, semicolon, quote, backtick
        0xE1, 0x31, 0x1D, 0x1B, 0x06, 0x19, 0x05, 0x11, 0x10, 0x36, 0x37, 0x38, 0xE5, // Shift, backslash, Z to M, comma, period, slash, Shift
        0x55, 0xE2, 0x2C, 0x39, 0x3A, 0x3B, 0x3C, 0x3D, 0x3E, 0x3F, 0x40, 0x41, 0x42, 0x43, // Numpad times, Alt, Space, Caps Lock, F1 to F10
        0x53, 0x47, 0x5F, 0x60, 0x61, 0x56, 0x5C, 0x5D, 0x5E, 0x57, 0x59, 0x5A, 0x5B, 0x62, 0x63, // Num Lock, Scroll Lock, the numpad
        0, 0, 0x64, 0x44, 0x45, // the key beside the left Shift in Europe, F11, F12
    )

    /** Those with the flag for a second key of the same kind. */
    private val extended = mapOf(
        0x1C to 0x58, 0x1D to 0xE4, 0x35 to 0x54, 0x38 to 0xE6, 0x47 to 0x4A, 0x48 to 0x52, 0x49 to 0x4B, 0x4B to 0x50, 0x4D to 0x4F,
        0x4F to 0x4D, 0x50 to 0x51, 0x51 to 0x4E, 0x52 to 0x49, 0x53 to 0x4C, 0x5B to 0xE3, 0x5C to 0xE7, 0x5D to 0x65,
    )

    override fun key(vk: Int, scan: Int, isExtended: Boolean, caps: Boolean, held: Collection<Int>): Int? {
        // Windows knows whether Num Lock is on. The phone would have to guess, so it gets the plain digits.
        if (vk == 0x60) return 0x27
        if (vk in 0x61..0x69) return 0x1E + vk - 0x61
        if (vk == 0x6E) return 0x37
        // Keys that a program types carry no scan code.
        val code = if (scan != 0) scan else User32.INSTANCE.MapVirtualKeyEx(vk, WinUser.MAPVK_VK_TO_VSC, null)
        // Without Num Lock the numpad has the arrows, but not their flag.
        val isArrow = vk in 0x21..0x28 || vk == 0x2D || vk == 0x2E
        if (isExtended || isArrow) extended[code]?.let { return it }
        return plain.getOrNull(code - 1)?.takeIf { it != 0 }
    }

    /** The other way around, for keys that come from another device: the scan code, with [EXTENDED] for the second key of a kind. */
    fun scanCode(usage: Int): Int? = codes[usage]

    const val EXTENDED = 0x100

    private val codes: Map<Int, Int> by lazy {
        extended.entries.associate { (code, usage) -> usage to (code or EXTENDED) } + mapOf(0x46 to (0x37 or EXTENDED)) +
            plain.withIndex().filter { it.value != 0 }.associate { it.value to it.index + 1 }
    }

    /** Print Screen, Num and Scroll Lock, and the media keys. Caps Lock goes to the phone, which keeps its own. */
    override fun staysWithWindows(vk: Int) = vk == 0x90 || vk == 0x91 || vk == 0x2C || vk in 0xA6..0xB7
}
