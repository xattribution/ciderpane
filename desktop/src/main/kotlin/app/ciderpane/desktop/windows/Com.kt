package app.ciderpane.desktop.windows

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.IOException
import java.util.UUID

/** A call that Windows refused. */
class WindowsError(what: String, val code: Int) : IOException("$what: 0x${Integer.toHexString(code)}")

/** Calls method number [method] of the COM object at this address, and gives what it returns. */
internal fun Pointer.com(method: Int, vararg arguments: Any?): Int =
    Function.getFunction(getPointer(0).getPointer(method * 8L)).invokeInt(arrayOf(this, *arguments))

/** The same for methods that return nothing. */
internal fun Pointer.comVoid(method: Int, vararg arguments: Any?) =
    Function.getFunction(getPointer(0).getPointer(method * 8L)).invokeVoid(arrayOf(this, *arguments))

/** The object that method number [method] makes, which it puts at its last argument. */
internal fun Pointer.make(what: String, method: Int, vararg arguments: Any?): Pointer {
    val made = PointerByReference()
    succeed(what, com(method, *arguments, made))
    return made.value
}

internal fun Pointer.release() {
    com(2)
}

internal fun succeed(what: String, code: Int) {
    if (code < 0) throw WindowsError(what, code)
}

/** As Windows keeps it: the first three parts little endian. */
internal fun guid(text: String): Memory = UUID.fromString(text).let { id ->
    Memory(16).apply {
        setInt(0, (id.mostSignificantBits ushr 32).toInt())
        setShort(4, (id.mostSignificantBits ushr 16).toShort())
        setShort(6, id.mostSignificantBits.toShort())
        setLong(8, java.lang.Long.reverseBytes(id.leastSignificantBits))
    }
}
