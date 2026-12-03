package mayday.alerting.domain.primary

import kotlin.test.Test
import kotlin.test.assertEquals
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.alerting.domain.primary.Alerts
import mayday.alerting.domain.model.AlertSignal
import mayday.shared.domain.model.DomainEvent

@ComponentTest
class AlertAnnounceWindowTest {
    @Autowired private lateinit var clock: TestClock
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: Alerts

    @Test
    fun `repeats that change only the count announce at most one event in 10 seconds`() = suspendTest {
        val events = java.util.concurrent.CopyOnWriteArrayList<DomainEvent>()
        f.events.subscribe { if (it.type == "alert.updated") events += it }
        val signal = AlertSignal("Noisy probe", Severity.SEV4, "checkout")
        alerts.ingest(f.member, signal)
        repeat(100) { alerts.ingest(f.member, signal) }
        assertEquals(1, events.size)
        clock.at = clock.at.plusSeconds(11)
        alerts.ingest(f.member, signal)
        assertEquals(2, events.size)
        alerts.ingest(f.member, signal.copy(severity = Severity.SEV2))
        assertEquals(3, events.size, "a severity change is announced at once")
    }
}
