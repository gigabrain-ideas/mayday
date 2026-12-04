package mayday.policy.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.primary.Alerts
import mayday.audit.domain.primary.AuditTrail
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.OrganizationService
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.services.PolicyService
import mayday.shared.application.mcp.MaydayTools
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals

/** Two instances share storage and events, as replicas share PostgreSQL and LISTEN/NOTIFY. */
@ComponentTest
class PolicyReplicaTest {
    @Autowired private lateinit var f: Fixture

    @Autowired private lateinit var alerts: Alerts

    @Autowired private lateinit var identity: Identity

    @Autowired private lateinit var incidents: Incidents

    @Autowired private lateinit var maydayTools: MaydayTools

    @Autowired private lateinit var tools: ToolCatalog
    private val replica by lazy {
        PolicyService(
            f.store.settings,
            f.store.changeRequests,
            OrganizationService(f.store.projects, f.store.teams, f.clock),
            f.events,
            f.clock,
            AuditTrail.none,
            emptyList(),
        )
    }

    @Test
    fun `another instance sees a direct setting change`() =
        suspendTest {
            assertEquals("false", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
            asCaller(f.admin) { f.policy.set(Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", Enforcement.NONE) }
            assertEquals("true", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        }

    @Test
    fun `another instance sees a setting from an approved change request`() =
        suspendTest {
            assertEquals("false", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
            val cr =
                asCaller(f.lead) { f.policy.requestChange(Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", "Our agent writes the timeline") }
            asCaller(f.admin) { f.policy.decide(cr.id, true, "ok") }
            assertEquals("true", f.policy.effective(listOf(f.team.id))[Keys.MCP_WRITE])
            assertEquals("true", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE], "the other instance keeps a stale cache")
        }
}
