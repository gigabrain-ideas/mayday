package mayday.infrastructure.inmemory

import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay

/** Records every page that the escalation context sends. */
@TestComponent
class RecordingPager : mayday.escalation.ports.secondary.Pager {
    val pages = CopyOnWriteArrayList<mayday.escalation.domain.model.PageNotice>()
    @Volatile var fail = false
    /** Time before the pager answers, like a webhook that times out. */
    @Volatile var delayMs = 0L
    override suspend fun page(notice: mayday.escalation.domain.model.PageNotice) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        if (fail) throw IllegalStateException("Pager endpoint answered HTTP 503")
        pages += notice
    }
}
