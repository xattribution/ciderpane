package app.ciderpane.core

import dev.sebastiano.geppetto.session.engine.EndReason
import dev.sebastiano.geppetto.session.transport.TransportException

/** What to tell the user: what happened and, where there is something, what to do. */
fun EndReason.message(): String = when (this) {
    EndReason.NoAnswer -> NO_ANSWER
    EndReason.ClosedByMac -> "The Mac closed the connection."
    EndReason.TookTooLong -> "The Mac took too long to answer."
    EndReason.NotAMac -> "This computer isn't a Mac with Screen Sharing turned on."
    is EndReason.UnsupportedServer, EndReason.NoHighPerformance -> "This needs a Mac with Apple silicon and macOS 14 or later."
    EndReason.BadCredentials -> "The user name or password is wrong, or this account isn't allowed to share the screen."
    EndReason.CredentialsTooLong -> "The user name and password must each be shorter than 64 bytes."
    is EndReason.RefusedByMac -> "The Mac refused the connection: $words"
    EndReason.LostProof -> "This Mac proved its identity before, but not this time, so your password was not sent."
    EndReason.NotEncrypted -> "This Mac would not encrypt the session, so Ciderpane didn't open it."
    EndReason.NotProved -> "This computer couldn't prove that it is your Mac."
    is EndReason.SomeoneElseAtTheMac -> "$consoleUser is using this Mac, and it offers no separate session."
    EndReason.OwnSessionDeclined -> "The Mac declined a separate session for this account."
    EndReason.HeldByAnotherViewer -> "Another device is viewing this Mac. Disconnect it, then try again."
    EndReason.MacPortsTaken -> "Another app on the Mac is using the ports that carry its picture."
    is EndReason.MediaRefused, is EndReason.UnusablePorts, EndReason.StreamNotStarted -> "The Mac couldn't start its picture."
    EndReason.PortsInUseHere -> PORTS_IN_USE
    EndReason.PicturesBlocked -> "The Mac's picture isn't getting through. A firewall or VPN may be blocking UDP ports 5900 to 5902."
    EndReason.NoPicture -> "The Mac sent no picture. Close any other remote desktop app connected to it, then try again."
    EndReason.PicturesStopped -> "The Mac's picture stopped."
    is EndReason.HeavyLoss -> "The network lost $percent% of the Mac's picture."
    EndReason.StoppedResponding -> "The Mac stopped responding."
    is EndReason.ConnectionFailed -> when (error) {
        is TransportException.TimedOut -> NO_ANSWER
        is TransportException.Unreachable -> "The Mac can't be reached. Check its address, and that both devices are on the same network or VPN."
        is TransportException.Closed, is TransportException.Broken -> "The connection to the Mac was lost."
        is TransportException.AddressInUse -> PORTS_IN_USE
        else -> "The connection to the Mac failed."
    }
    is EndReason.Unexpected -> "The connection failed unexpectedly."
    EndReason.Disconnected -> "Disconnected."
}

private const val NO_ANSWER = "The Mac didn't answer. Check that it's on and that Screen Sharing is turned on."
private const val PORTS_IN_USE = "Another window here is already connected to this Mac."
