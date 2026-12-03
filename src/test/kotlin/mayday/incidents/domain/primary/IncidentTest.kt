package mayday.incidents.domain.primary

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.primary.Alerts
import mayday.identity.domain.primary.Identity
import mayday.shared.application.mcp.MaydayTools
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.NotFound

@ComponentTest
class IncidentTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var incidents: Incidents
    @Autowired private lateinit var maydayTools: MaydayTools
    @Autowired private lateinit var tools: ToolCatalog
    private val svc get() = incidents

    @Test
    fun `incidents get monotonic keys with the configured prefix`() = suspendTest {
        val a = svc.declare(f.member, NewIncident("A", severity = Severity.SEV3, teamIds = listOf("checkout")))
        f.policy.set(f.admin, Scope.ORG, "org", Keys.INCIDENT_PREFIX, "OPS", Enforcement.NONE)
        val b = svc.declare(f.member, NewIncident("B", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        assertEquals("INC-1", a.key)
        assertEquals("OPS-2", b.key)
        assertEquals(b.id, svc.get(f.viewer, "OPS-2").id)
        assertEquals(b.id, svc.get(f.viewer, "2").id)
    }

    @Test
    fun `postmortem is mandatory by policy and gets a due date on resolution`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("Down", severity = Severity.SEV1, teamIds = listOf(f.team.id)))
        assertTrue(i.postmortemRequired)
        assertFailsWith<Invalid> { svc.update(f.member, i.key, IncidentPatch(postmortemRequired = false)) }
        val r = svc.update(f.member, i.key, IncidentPatch(status = IncidentStatus.RESOLVED))
        assertNotNull(r.resolvedAt)
        assertNotNull(r.impactEndedAt)
        assertEquals(Duration.ofDays(7), Duration.between(r.resolvedAt, r.postmortemDueAt))
        val low = svc.declare(f.member, NewIncident("Slow", severity = Severity.SEV4, teamIds = listOf(f.team.id)))
        assertFalse(low.postmortemRequired)
        assertTrue(svc.update(f.member, low.key, IncidentPatch(postmortemRequired = true)).postmortemRequired)
    }

    @Test
    fun `reopening clears the resolution time`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        svc.update(f.member, i.key, IncidentPatch(status = IncidentStatus.RESOLVED))
        val reopened = svc.update(f.member, i.key, IncidentPatch(status = IncidentStatus.INVESTIGATING))
        assertNull(reopened.resolvedAt)
    }

    @Test
    fun `every change is on the timeline`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        svc.update(f.member, i.key, IncidentPatch(severity = Severity.SEV2, status = IncidentStatus.IDENTIFIED, title = "Y"))
        svc.addEntry(f.member, i.key, "Rolled back")
        val kinds = svc.timeline(f.viewer, i.key).map { it.kind }
        assertEquals(listOf(EntryKind.STATUS, EntryKind.ALERT, EntryKind.STATUS, EntryKind.SEVERITY, EntryKind.FIELD, EntryKind.NOTE), kinds)
    }

    @Test
    fun `viewers read but cannot write and stale versions are rejected`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        assertFailsWith<Forbidden> { svc.declare(f.viewer, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
        assertFailsWith<Forbidden> { svc.addEntry(f.viewer, i.key, "hi") }
        svc.update(f.member, i.key, IncidentPatch(title = "new"))
        assertFailsWith<Conflict> { svc.update(f.member, i.key, IncidentPatch(title = "stale", version = 1)) }
    }

    @Test
    fun `incidents need a title and a known team`() = suspendTest {
        assertFailsWith<Invalid> { svc.declare(f.member, NewIncident(" ", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
        assertFailsWith<NotFound> { svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf("nope"))) }
        assertFailsWith<Invalid> { svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = emptyList())) }
    }
}
