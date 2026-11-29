package mayday.policy.ports.primary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import mayday.ComponentTest
import mayday.Fixture
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingLocked
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.suspendTest

@ComponentTest
class PolicyTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog
    private val policy get() = f.policy

    @Test
    fun `defaults apply when nothing is set`() = suspendTest {
        assertEquals("SEV2", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
    }

    @Test
    fun `team admins override within the admin minimum and cannot go below it`() = suspendTest {
        policy.set(f.admin, Scope.ORG, "org", Keys.POSTMORTEM_MIN_SEVERITY, "SEV2", Enforcement.MINIMUM)
        policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV4", Enforcement.NONE)
        assertEquals("SEV4", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
        assertFailsWith<SettingLocked> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", Enforcement.NONE) }
        assertFailsWith<SettingLocked> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "NONE", Enforcement.NONE) }
    }

    @Test
    fun `locked settings cannot change and a change request grants an exception`() = suspendTest {
        policy.set(f.admin, Scope.ORG, "org", Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.LOCKED)
        assertFailsWith<SettingLocked> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.AGENT_AUTO_ANALYSIS, "true", Enforcement.NONE) }
        val cr = policy.requestChange(f.lead, Scope.TEAM, f.team.id, Keys.AGENT_AUTO_ANALYSIS, "true", "Our agent is safe")
        assertFailsWith<Forbidden> { policy.decide(f.lead, cr.id, true, "") }
        policy.decide(f.admin, cr.id, true, "OK")
        assertEquals("true", policy.effective(listOf(f.team.id))[Keys.AGENT_AUTO_ANALYSIS])
        assertEquals("false", policy.effective(listOf(f.other.id))[Keys.AGENT_AUTO_ANALYSIS])
    }

    @Test
    fun `only admins enforce and members cannot change team settings`() = suspendTest {
        assertFailsWith<Forbidden> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.LOCKED) }
        assertFailsWith<Forbidden> { policy.set(f.member, Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
        assertFailsWith<Forbidden> { policy.set(f.lead, Scope.TEAM, f.other.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
        assertFailsWith<Invalid> { policy.set(f.admin, Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "500", Enforcement.NONE) }
        assertFailsWith<Invalid> { policy.set(f.admin, Scope.TEAM, f.team.id, Keys.INCIDENT_PREFIX, "X", Enforcement.NONE) }
    }

    @Test
    fun `multi-team values resolve to the strictest`() = suspendTest {
        policy.set(f.admin, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV4", Enforcement.NONE)
        policy.set(f.admin, Scope.TEAM, f.other.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", Enforcement.NONE)
        assertEquals("SEV4", policy.effective(listOf(f.team.id, f.other.id))[Keys.POSTMORTEM_MIN_SEVERITY])
    }

    @Test
    fun `project settings apply to their teams`() = suspendTest {
        policy.set(f.admin, Scope.PROJECT, f.project.id, Keys.POSTMORTEM_DUE_DAYS, "3", Enforcement.NONE)
        assertEquals("3", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
        assertEquals("7", policy.effective(listOf(f.other.id))[Keys.POSTMORTEM_DUE_DAYS])
    }
}
