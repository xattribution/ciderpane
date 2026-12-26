package app.ciderpane.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Decides whether a lost session is opened again, and how long to wait first.
 *
 * Only a session that once showed a picture is retried: a first connection that fails needs the user.
 * Trying goes on for [giveUpAfter]. Sessions that keep dying right after they start mean something is
 * wrong that another try will not fix, so [MAX_SHORT_SESSIONS] of those in a row end it too.
 */
class RetryPolicy(private val giveUpAfter: Duration = 10.minutes) {
    private var hasBeenLive = false
    private var shortSessions = 0
    private var pause = FIRST_PAUSE
    private var trying = Duration.ZERO

    /**
     * An attempt ended. [liveFor] is how long it showed pictures, or null if it never did, and
     * [attemptTook] how long it lasted in all. Returns the pause before the next try, or null to stop.
     */
    fun next(canRetry: Boolean, liveFor: Duration?, attemptTook: Duration): Duration? {
        if (liveFor != null) {
            hasBeenLive = true
            shortSessions = if (liveFor < SHORT_SESSION) shortSessions + 1 else 0
            pause = FIRST_PAUSE
            trying = Duration.ZERO
        } else {
            trying += attemptTook
        }
        if (!hasBeenLive || !canRetry || shortSessions >= MAX_SHORT_SESSIONS || trying >= giveUpAfter) return null
        val now = pause
        trying += now
        pause = minOf(pause * 2, LONGEST_PAUSE)
        return now
    }

    companion object {
        val FIRST_PAUSE = 1.seconds
        val LONGEST_PAUSE = 5.seconds
        val SHORT_SESSION = 30.seconds
        const val MAX_SHORT_SESSIONS = 3
    }
}
