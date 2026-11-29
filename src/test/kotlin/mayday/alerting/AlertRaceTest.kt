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

@ComponentTest
@org.springframework.context.annotation.Import(HookedIncidentAlertsConfig::class)
class AlertRaceTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var hook: HookedIncidentAlerts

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
