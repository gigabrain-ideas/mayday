package mayday.alerting.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.secondary.inmemory.HookedIncidentAlerts
import mayday.organization.domain.services.asCaller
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
class AlertRaceTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val alertsQ: AlertQueries,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
        private val hook: HookedIncidentAlerts,
    ) {
        @Test
        fun `alerts raised by an update that loses a race are withdrawn`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                hook.afterAddedTeams = { asCaller(f.lead) { incidents.update(inc.key, IncidentPatch(title = "Concurrent change")) } }
                assertFailsWith<Conflict> {
                    asCaller(
                        f.member,
                    ) { incidents.update(inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                }
                val orphan = asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.single { it.teamIds == listOf(f.other.id) }
                assertEquals(AlertStatus.RESOLVED, orphan.status, "no alert stays firing without a link")
                assertEquals(inc.alertIds, asCaller(f.admin) { incidentsQ.get(inc.key) }.alertIds)
            }
    }
