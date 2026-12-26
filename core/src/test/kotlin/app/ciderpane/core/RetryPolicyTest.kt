package app.ciderpane.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class RetryPolicyTest {
    @Test
    fun `a first connection that fails is left to the user`() =
        assertNull(RetryPolicy().next(canRetry = true, liveFor = null, attemptTook = 3.seconds))

    @Test
    fun `a lost session is tried again with growing pauses`() {
        val policy = RetryPolicy()
        assertEquals(1.seconds, policy.next(true, 5.minutes, 5.minutes))
        assertEquals(2.seconds, policy.next(true, null, 1.seconds))
        assertEquals(4.seconds, policy.next(true, null, 1.seconds))
        assertEquals(5.seconds, policy.next(true, null, 1.seconds))
    }

    @Test
    fun `a rejected password is not tried again`() {
        val policy = RetryPolicy()
        policy.next(true, 5.minutes, 5.minutes)
        assertNull(policy.next(canRetry = false, liveFor = null, attemptTook = 1.seconds))
    }

    @Test
    fun `sessions that keep dying at once stop after three`() {
        val policy = RetryPolicy()
        assertNotNull(policy.next(true, 2.seconds, 4.seconds))
        assertNotNull(policy.next(true, 2.seconds, 4.seconds))
        assertNull(policy.next(true, 2.seconds, 4.seconds))
    }

    @Test
    fun `it gives up after ten minutes away`() {
        val policy = RetryPolicy()
        policy.next(true, 5.minutes, 5.minutes)
        assertNotNull(policy.next(true, null, 5.minutes))
        assertNull(policy.next(true, null, 6.minutes))
    }
}
