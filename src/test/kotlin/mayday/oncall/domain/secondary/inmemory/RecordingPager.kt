package mayday.oncall.domain.secondary.inmemory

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

    override fun reset() {
        pages.clear()
        fail = false
    }

    override suspend fun page(notice: PageNotice) {
        if (fail) throw IllegalStateException("Pager endpoint answered HTTP 503")
        pages += notice
    }
}
