package mayday.oncall.domain.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Unavailable
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.random.Random

private const val ATTEMPTS = 5
private val log = Logger.getLogger("mayday.oncall")

/**
 * Runs [change] again after a lost race or while the database is busy. It follows a change that is saved already, so the caller
 * cannot undo or repeat it: a change that fails goes to the log, and the result is null.
 */
internal suspend fun <T : Any> retryLostRace(
    what: String,
    change: suspend () -> T,
): T? {
    for (attempt in 1..ATTEMPTS) {
        try {
            return change()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attempt == ATTEMPTS || (e !is Conflict && e !is Unavailable)) {
                log.log(Level.WARNING, "$what: failed, attempt $attempt of $ATTEMPTS", e)
                return null
            }
            delay(Random.nextLong(1, 25L shl attempt))
        }
    }
    return null
}
