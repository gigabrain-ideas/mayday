package mayday.escalation.domain.secondary.inmemory

import kotlinx.coroutines.delay
import mayday.escalation.domain.model.PageNotice
import mayday.escalation.domain.secondary.Pager
import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.CopyOnWriteArrayList

/** Records every page that the escalation context sends. */
@TestComponent
class RecordingPager : Pager {
    val pages = CopyOnWriteArrayList<PageNotice>()
    @Volatile var fail = false
    /** Time before the pager answers, like a webhook that times out. */
    @Volatile var delayMs = 0L
    override suspend fun page(notice: PageNotice) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        if (fail) throw IllegalStateException("Pager endpoint answered HTTP 503")
        pages += notice
    }
}
