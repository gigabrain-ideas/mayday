package mayday.oncall.domain.secondary.inmemory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import mayday.Gate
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

    /** While set, a page waits until the test opens the gate, like a slow webhook. */
    @Volatile var gate: Gate? = null

    override fun reset() {
        pages.clear()
        fail = false
        gate = null
    }

    override suspend fun page(notice: PageNotice) {
        gate?.let { runInterruptible(Dispatchers.IO) { it.pass() } }
        if (fail) throw IllegalStateException("Pager endpoint answered HTTP 503")
        pages += notice
    }
}
