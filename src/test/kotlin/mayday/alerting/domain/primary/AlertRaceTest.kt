package mayday.alerting.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.secondary.inmemory.HookedIncidentAlerts
import mayday.incidents.domain.secondary.inmemory.IncidentStoreOutage
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.primary.Escalations
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@ComponentTest
@Import(HookedIncidentAlerts::class, IncidentStoreOutage::class)
class AlertRaceTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val alertsQ: AlertQueries,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
        private val hook: HookedIncidentAlerts,
        private val outage: IncidentStoreOutage,
        private val escalations: Escalations,
    ) {
        @Test
        fun `alerts raised by an update that loses a race are withdrawn`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                hook.afterAddedTeams = { asCaller(f.lead) { incidents.update(inc.id, IncidentPatch(title = "Concurrent change")) } }
                assertFailsWith<Conflict> {
                    asCaller(
                        f.member,
                    ) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                }
                val orphan = asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.single { it.teamIds == listOf(f.other.id) }
                assertEquals(AlertStatus.RESOLVED, orphan.status, "no alert stays firing without a link")
                assertEquals(inc.alertIds, asCaller(f.admin) { incidentsQ.get(inc.id) }.alertIds)
            }

        @Test
        fun `the database fails while a severe alert opens its incident, the person on call is paged once and the next signal opens it`() =
            suspendTest {
                asCaller(f.lead) {
                    val levels = listOf(EscalationLevel(5, listOf(EscalationTarget(TargetKind.USER, f.memberUser.id))))
                    escalations.create(EscalationPolicyInput(f.team.id, "Default", levels = levels, teamDefault = true))
                }
                val severe = AlertSignal("DB down", Severity.SEV1, listOf("checkout"))
                outage.down = true
                assertFailsWith<Unavailable>("the sender tries again") { asCaller(f.member) { alerts.ingest(severe) } }
                outage.down = false
                val again = asCaller(f.member) { alerts.ingest(severe) }
                val incident = asCaller(f.viewer) { incidentsQ.list(IncidentFilter(), null, 10) }.items.single()
                assertEquals(incident.key, again.incidentKey)
                assertEquals(listOf(again.alert.id), incident.alertIds)
                assertEquals(listOf(again.alert.id), f.pager.pages.map { it.alertId })
            }
    }
