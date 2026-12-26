package app.ciderpane.desktop

import java.net.InetAddress
import java.net.ServerSocket

/**
 * A pretend Mac for the Android app in an emulator, which finds it at 10.0.2.2:[MAC]. It does what a
 * line sent to [CONTROL] says: `drop 3000`, `copy some text`, `received`, or `stop`.
 */
fun main() {
    val demo = DemoMac(fixedPort = MAC)
    println("ready")
    ServerSocket(CONTROL, 1, InetAddress.getLoopbackAddress()).use { server ->
        while (true) {
            server.accept().use { socket ->
                val words = socket.getInputStream().bufferedReader().readLine().orEmpty().split(" ", limit = 2)
                val answer = when (words[0]) {
                    "drop" -> demo.drop(words[1].toLong())
                    "copy" -> demo.copy(words[1])
                    "received" -> demo.received.joinToString("\n")
                    "stop" -> return demo.close()
                    else -> demo.toString()
                }
                socket.getOutputStream().write("$answer\n".toByteArray())
            }
        }
    }
}

private const val MAC = 47659
private const val CONTROL = 47660
