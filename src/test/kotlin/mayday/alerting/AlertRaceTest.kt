package mayday.alerting

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import mayday.ComponentTest
import mayday.Fixture
import mayday.incidents.IncidentPatch
import mayday.incidents.NewIncident
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import mayday.incidents.IncidentService

@ComponentTest
@Import(HookedIncidentAlerts::class)
class AlertRaceTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: AlertService
    @Autowired private lateinit var incidents: IncidentService
    @Autowired private lateinit var hook: HookedIncidentAlerts

    @Test
    fun `alerts raised by an update that loses a race are withdrawn`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        hook.afterAddedTeams = { incidents.update(f.lead, inc.key, IncidentPatch(title = "Concurrent change")) }
        assertFailsWith<mayday.shared.domain.model.Conflict> { incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
        val orphan = alerts.list(f.admin, AlertFilter(), null, 100).items.single { it.teamId == f.other.id }
        assertEquals(AlertStatus.RESOLVED, orphan.status, "no alert stays firing without a link")
        assertEquals(inc.alertIds, incidents.get(f.admin, inc.key).alertIds)
    }
}
