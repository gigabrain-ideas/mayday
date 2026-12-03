package mayday.alerting.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.secondary.inmemory.HookedIncidentAlerts
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@ComponentTest
@Import(HookedIncidentAlerts::class)
class AlertRaceTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var incidents: Incidents
    @Autowired private lateinit var hook: HookedIncidentAlerts

    @Test
    fun `alerts raised by an update that loses a race are withdrawn`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        hook.afterAddedTeams = { incidents.update(f.lead, inc.key, IncidentPatch(title = "Concurrent change")) }
        assertFailsWith<Conflict> { incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
        val orphan = alerts.list(f.admin, AlertFilter(), null, 100).items.single { it.teamId == f.other.id }
        assertEquals(AlertStatus.RESOLVED, orphan.status, "no alert stays firing without a link")
        assertEquals(inc.alertIds, incidents.get(f.admin, inc.key).alertIds)
    }
}
