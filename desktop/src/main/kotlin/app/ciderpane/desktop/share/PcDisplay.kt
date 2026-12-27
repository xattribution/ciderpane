package app.ciderpane.desktop.share

import app.ciderpane.desktop.windows.com
import app.ciderpane.desktop.windows.guid
import app.ciderpane.desktop.windows.make
import app.ciderpane.desktop.windows.release
import app.ciderpane.desktop.windows.succeed
import app.ciderpane.link.Message
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.Rectangle

/** One of this PC's screens, in real pixels. */
data class PcDisplay(
    /** The number in the name that Windows has for it. */
    val id: Int,
    val area: Rectangle,
    /** How far its picture is turned, in quarters. */
    val turns: Int,
    /** Which graphics card it is on, and which of that card's screens it is. */
    val card: Int,
    val output: Int,
    val isNvidia: Boolean,
    val dotsPerInch: Int,
) {
    val isMain get() = area.x == 0 && area.y == 0

    companion object {
        private interface Dxgi : Library {
            fun CreateDXGIFactory1(kind: Pointer, made: PointerByReference): Int
        }

        private interface Shcore : Library {
            fun GetDpiForMonitor(monitor: Pointer, kind: Int, x: IntByReference, y: IntByReference): Int
        }

        private val dxgi by lazy { Native.load("dxgi", Dxgi::class.java) }
        private val shcore by lazy { Native.load("shcore", Shcore::class.java) }
        private const val NVIDIA = 0x10DE

        /** Those that are on, the main one first and then from left to right. */
        fun all(): List<PcDisplay> = inRealPixels {
            val made = PointerByReference()
            succeed("CreateDXGIFactory1", dxgi.CreateDXGIFactory1(guid("770aae78-f26f-4dba-a829-253c83d1b387"), made))
            val factory = made.value
            val found = ArrayList<PcDisplay>()
            try {
                each(factory, ENUM_ADAPTERS) { card, adapter ->
                    val about = Memory(304).also { adapter.com(GET_ADAPTER, it) }
                    each(adapter, ENUM_OUTPUTS) { number, output ->
                        val desc = Memory(96).also { output.com(GET_OUTPUT, it) }
                        if (desc.getInt(80) != 0) {
                            val (left, top, right, bottom) = desc.getIntArray(64, 4).toList()
                            val x = IntByReference(96)
                            shcore.GetDpiForMonitor(desc.getPointer(88), 0, x, IntByReference())
                            val name = desc.getWideString(0)
                            found += PcDisplay(
                                name.takeLastWhile(Char::isDigit).toIntOrNull() ?: (100 + found.size), Rectangle(left, top, right - left, bottom - top),
                                maxOf(0, desc.getInt(84) - 1), card, number, about.getInt(256) == NVIDIA, x.value,
                            )
                        }
                    }
                }
            } finally {
                factory.release()
            }
            found.sortedWith(compareBy({ !it.isMain }, { it.area.x }, { it.area.y }))
        }

        private const val ENUM_ADAPTERS = 7
        private const val ENUM_OUTPUTS = 7
        private const val GET_ADAPTER = 8
        private const val GET_OUTPUT = 7

        private fun each(owner: Pointer, method: Int, use: (Int, Pointer) -> Unit) {
            var number = 0
            while (true) {
                val item = runCatching { owner.make("next", method, number) }.getOrNull() ?: return
                try {
                    use(number, item)
                } finally {
                    item.release()
                }
                number++
            }
        }
    }
}

fun List<PcDisplay>.described(): List<Message.Display> = mapIndexed { at, it ->
    Message.Display(it.id, if (size == 1) "Screen" else "Screen ${at + 1}", it.area.width, it.area.height, it.dotsPerInch)
}
