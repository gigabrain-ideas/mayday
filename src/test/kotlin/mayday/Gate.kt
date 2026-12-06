package mayday

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Holds calls of a test double, for example a slow webhook, until the test opens it.
 * The test learns from [awaitWaiting] that a call waits, so it needs no fixed pause.
 */
class Gate {
    private val opened = CountDownLatch(1)
    private val waiting = CountDownLatch(1)

    /** Called by the test double: waits until the test opens the gate. */
    fun pass() {
        waiting.countDown()
        check(opened.await(30, TimeUnit.SECONDS)) { "the test did not open the gate in 30 seconds" }
    }

    /** Returns when a call waits at the gate. */
    fun awaitWaiting() = check(waiting.await(10, TimeUnit.SECONDS)) { "no call reached the gate in 10 seconds" }

    fun open() = opened.countDown()
}
