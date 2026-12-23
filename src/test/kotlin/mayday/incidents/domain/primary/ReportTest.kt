package mayday.incidents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.ReportQuery
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

@ComponentTest
class ReportTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val clock: TestClock,
        private val incidents: Incidents,
        private val reports: Reports,
    ) {
        @Test
        fun `a viewer who names no period gets the report of the last 30 days`() =
            suspendTest {
                val declared = clock.instant()
                asCaller(f.member) { incidents.declare(NewIncident("Down", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                clock.advance(Duration.ofDays(30))
                val report = asCaller(f.viewer) { reports.report(ReportQuery()) }
                assertEquals(1, report.incidents, "declared exactly 30 days ago")
                assertEquals(declared to clock.instant(), report.query.from to report.query.to)
                clock.advance(Duration.ofSeconds(1))
                assertEquals(0, asCaller(f.viewer) { reports.report(ReportQuery()) }.incidents)
                val past = ReportQuery(to = declared.plusSeconds(1))
                assertEquals(1, asCaller(f.viewer) { reports.report(past) }.incidents, "the 30 days end at the given time")
            }
    }
