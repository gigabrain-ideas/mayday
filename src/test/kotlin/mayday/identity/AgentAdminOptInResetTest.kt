package mayday.identity

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.agents.AgentService
import mayday.alerting.AlertService
import mayday.incidents.IncidentService

/** When the organization stops allowing admin rights through token exchange, every opt-in ends. */
@ComponentTest
class AgentAdminOptInResetTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var agents: AgentService
    @Autowired private lateinit var alerts: AlertService
    @Autowired private lateinit var identity: IdentityService
    @Autowired private lateinit var incidents: IncidentService

    private suspend fun org(value: String?) =
        if (value == null) f.policy.clear(f.admin, Scope.ORG, "org", Keys.AGENT_EXCHANGE_ADMIN)
        else { f.policy.set(f.admin, Scope.ORG, "org", Keys.AGENT_EXCHANGE_ADMIN, value, Enforcement.NONE); Unit }

    private suspend fun optedIn() = identity.user(f.adminUser.id).allowAgentAdmin

    @Test
    fun `turning the organization setting off clears the opt-in and it stays off when allowed again`() = suspendTest {
        org("true")
        identity.setAgentAdmin(f.admin, true)
        org("false")
        assertFalse(optedIn())
        org("true")
        assertFalse(optedIn(), "the administrator must opt in again")
    }

    @Test
    fun `removing the organization value also clears the opt-in`() = suspendTest {
        org("true")
        identity.setAgentAdmin(f.admin, true)
        org(null)
        assertFalse(optedIn())
    }

    @Test
    fun `other organization changes and a repeated allow keep the opt-in`() = suspendTest {
        org("true")
        identity.setAgentAdmin(f.admin, true)
        f.policy.set(f.admin, Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE)
        org("true")
        assertTrue(optedIn())
    }
}
