package mayday.policy.ports.primary

import kotlin.test.Test
import kotlin.test.assertEquals
import mayday.ComponentTest
import mayday.Fixture
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.suspendTest

/** Two instances share storage and events, as replicas share PostgreSQL and LISTEN/NOTIFY. */
@ComponentTest
class PolicyReplicaTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog
    private val replica by lazy { mayday.policy.domain.logic.PolicyService(f.store.settings, f.store.changeRequests, mayday.directory.domain.logic.DirectoryService(f.store.projects, f.store.teams, f.clock), f.events, f.clock, mayday.audit.ports.primary.AuditTrail.none, emptyList()) }

    @Test
    fun `another instance sees a direct setting change`() = suspendTest {
        assertEquals("false", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        f.policy.set(f.admin, Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", Enforcement.NONE)
        assertEquals("true", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
    }

    @Test
    fun `another instance sees a setting from an approved change request`() = suspendTest {
        assertEquals("false", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        val cr = f.policy.requestChange(f.lead, Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", "Our agent writes the timeline")
        f.policy.decide(f.admin, cr.id, true, "ok")
        assertEquals("true", f.policy.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        assertEquals("true", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE], "the other instance keeps a stale cache")
    }
}
