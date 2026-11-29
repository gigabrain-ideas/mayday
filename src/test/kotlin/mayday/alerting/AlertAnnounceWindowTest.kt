package mayday.alerting

import kotlin.test.Test
import kotlin.test.assertEquals
import mayday.ComponentTest
import mayday.Fixture
import mayday.TestClock
import mayday.shared.domain.model.Severity
import mayday.suspendTest

@ComponentTest
class AlertAnnounceWindowTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var clock: TestClock
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService

    @Test
    fun `repeats that change only the count announce at most one event in 10 seconds`() = suspendTest {
        val events = java.util.concurrent.CopyOnWriteArrayList<mayday.shared.domain.model.DomainEvent>()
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
