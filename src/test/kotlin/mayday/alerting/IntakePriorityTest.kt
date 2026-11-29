package mayday.alerting

import kotlin.test.Test
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import mayday.alerting.domain.model.Alert
import mayday.alerting.ports.primary.Alerts
import mayday.alerting.domain.model.AlertSignal

/** Alert intake runs as critical work, so storage keeps connections for it when reads saturate the pool. */
@ComponentTest
@Import(CriticalWorkProbe::class)
class IntakePriorityTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var probe: CriticalWorkProbe

    @Test
    fun `alert intake writes run as critical work`() = suspendTest {
        alerts.ingest(f.admin, AlertSignal("Disk full", Severity.SEV4, f.team.slug))
        assertTrue(probe.critical.isNotEmpty() && probe.critical.all { it }, "saves outside critical work: ${probe.critical}")
    }
}
