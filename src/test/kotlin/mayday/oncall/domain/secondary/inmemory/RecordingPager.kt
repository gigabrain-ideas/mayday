package mayday.oncall.domain.secondary.inmemory

import kotlinx.coroutines.delay
import mayday.Resettable
import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.secondary.Pager
import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.CopyOnWriteArrayList

/** Records every page that the escalation context sends. */
@TestComponent
class RecordingPager :
    Pager,
    Resettable {
    val pages = CopyOnWriteArrayList<PageNotice>()

    @Volatile var fail = false

    /** Time before the pager answers, like a webhook that times out. */
    @Volatile var delayMs = 0L

    override fun reset() {
        pages.clear()
        fail = false
        delayMs = 0
    }

    override suspend fun page(notice: PageNotice) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        if (fail) throw IllegalStateException("Pager endpoint answered HTTP 503")
        pages += notice
    }
}
