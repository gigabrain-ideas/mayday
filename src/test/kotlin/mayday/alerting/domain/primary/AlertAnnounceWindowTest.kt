package mayday.alerting.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals

@ComponentTest
class AlertAnnounceWindowTest
    @Autowired
    constructor(
        private val clock: TestClock,
        private val f: Fixture,
        private val alerts: Alerts,
    ) {
        @Test
        fun `repeats that change only the count announce at most one event in 10 seconds`() =
            suspendTest {
                val events = java.util.concurrent.CopyOnWriteArrayList<DomainEvent>()
                f.events.subscribe { if (it.type == "alert.updated") events += it }
                val signal = AlertSignal("Noisy probe", Severity.SEV4, listOf("checkout"))
                asCaller(f.member) { alerts.ingest(signal) }
                repeat(100) { asCaller(f.member) { alerts.ingest(signal) } }
                assertEquals(1, events.size)
                clock.at = clock.at.plusSeconds(11)
                asCaller(f.member) { alerts.ingest(signal) }
                assertEquals(2, events.size)
                asCaller(f.member) { alerts.ingest(signal.copy(severity = Severity.SEV2)) }
                assertEquals(3, events.size, "a severity change is announced at once")
            }
    }
