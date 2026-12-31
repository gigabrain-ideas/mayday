package mayday.oncall.domain.secondary

import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.supervisorScope
import mayday.oncall.domain.model.PageNotice

/** Port that delivers a page to people (webhook, SMS, push, chat). */
fun interface Pager {
    suspend fun page(notice: PageNotice)
}

/** Sends to all of [targets] at the same time. One that fails does not stop the others; the errors come at the end. */
suspend fun <T> sendToEach(
    targets: Collection<T>,
    send: suspend (T) -> Unit,
) = supervisorScope {
    val sends = targets.map { async { send(it) } }
    sends.joinAll()
    val errors = sends.mapNotNull { runCatching { it.await() }.exceptionOrNull() }
    errors.firstOrNull()?.let { first -> throw first.also { errors.drop(1).forEach(it::addSuppressed) } }
}
