package app.ciderpane.desktop.share

/** Whether the network and the encoder keep up with the screen. The times are from [System.nanoTime]. */
internal class Pace(/** From one picture to the next. */ private val betweenNs: Long) {
    private var heldSince = 0L
    private var held = 0L
    private var windowFrom = 0L
    private var bytes = 0L

    /** What went out in the last whole second. While pictures have to wait, that is what the network carries. */
    var mbps = 0.0
        private set

    fun sent(count: Int) {
        bytes += count
    }

    /** A picture is ready, but the one before is still waiting for the network. */
    fun holds(now: Long) {
        if (heldSince == 0L) heldSince = now
    }

    fun goesOn(now: Long) {
        if (heldSince != 0L) held += now - heldSince
        heldSince = 0
    }

    /** Once a second: true when the network has room, false when pictures had to wait a good part of it, and otherwise null. */
    fun change(now: Long): Boolean? {
        if (windowFrom == 0L) windowFrom = now
        if (now - windowFrom < WINDOW_NS) return null
        if (heldSince != 0L) {
            held += now - heldSince
            heldSince = now
        }
        val part = held.toDouble() / (now - windowFrom)
        mbps = bytes * 8e3 / (now - windowFrom)
        bytes = 0
        held = 0
        windowFrom = now
        return if (part > TOO_MUCH) false else if (part < LITTLE) true else null
    }

    private var average = 0.0
    private var count = 0

    /** Whether pictures have been taking so long to make that the next one is often there before. */
    fun isEncoderLate(tookNs: Long): Boolean {
        average = if (count == 0) tookNs.toDouble() else average + (tookNs - average) / 30
        // The first ones are whole pictures, and the encoder is just starting.
        return ++count > 60 && average > betweenNs * 0.75
    }

    private companion object {
        const val WINDOW_NS = 1_000_000_000L

        // A network with room holds nothing up. One that is just full holds up a few hundredths of every second, as measured.
        const val TOO_MUCH = 0.03
        const val LITTLE = 0.01
    }
}
