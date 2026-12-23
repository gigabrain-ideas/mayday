package mayday.oncall.domain.services

import mayday.shared.domain.model.Conflict
import java.util.logging.Level
import java.util.logging.Logger

private const val ATTEMPTS = 5
private val log = Logger.getLogger("mayday.oncall")

/**
 * Runs [change], which reads and saves, again after a lost race. It follows a change that is saved already, so the caller cannot
 * undo it: a change that loses each time goes to the log.
 */
internal suspend fun retryLostRace(
    what: String,
    change: suspend () -> Unit,
) {
    repeat(ATTEMPTS) {
        try {
            return change()
        } catch (e: Conflict) {
            if (it == ATTEMPTS - 1) log.log(Level.WARNING, "$what was not saved: others changed it at the same time", e)
        }
    }
}
