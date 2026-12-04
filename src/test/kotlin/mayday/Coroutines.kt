package mayday

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/** Runs a suspending test body on a real dispatcher, so background agent work and real-time waits behave as in production. */
fun suspendTest(block: suspend CoroutineScope.() -> Unit) {
    runBlocking(block = block)
}

/** Polls [condition] until it is true or the timeout ends. */
suspend fun eventually(
    timeoutMs: Long = 5000,
    message: String = "condition not met",
    condition: suspend () -> Boolean,
) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        if (condition()) return
        delay(10)
    }
    error(message)
}
