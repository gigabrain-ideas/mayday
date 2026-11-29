package mayday.identity

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.AgentAction
import mayday.agents.AgentInput
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest

/** Token exchange keeps the admin scope only when the organization allows it and the administrator turned it on for themselves. */
@ComponentTest
class AgentAdminExchangeTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService

    private suspend fun agent() = identity.authenticate(
        agents.create(f.admin, AgentInput("Bot", delivery = mayday.agents.Delivery.PULL, actions = setOf(AgentAction.ANALYZE))).token!!.secret)

    private suspend fun exchangedScopes(user: mayday.identity.User) =
        identity.authenticate(identity.exchange(identity.principalForUser(user), agent(), java.time.Duration.ofMinutes(5))).scopes

    private suspend fun orgAllows(allow: Boolean) = f.policy.set(f.admin, Scope.ORG, "org", Keys.AGENT_EXCHANGE_ADMIN, allow.toString(), Enforcement.NONE)

    private suspend fun fresh(u: mayday.identity.User) = identity.user(u.id)

    @Test
    fun `by default the exchanged token of an administrator has no admin scope`() = suspendTest {
        val scopes = exchangedScopes(f.adminUser)
        assertFalse(TokenScope.ADMIN in scopes)
        assertTrue(TokenScope.WRITE in scopes)
    }

    @Test
    fun `an administrator cannot opt in while the organization does not allow it`() = suspendTest {
        assertFailsWith<Forbidden> { identity.setAgentAdmin(f.admin, true) }
        assertFalse(fresh(f.adminUser).allowAgentAdmin)
    }

    @Test
    fun `the organization setting alone does not pass the admin scope`() = suspendTest {
        orgAllows(true)
        assertFalse(TokenScope.ADMIN in exchangedScopes(f.adminUser))
    }

    @Test
    fun `with both settings on the exchanged token keeps the admin scope`() = suspendTest {
        orgAllows(true)
        identity.setAgentAdmin(f.admin, true)
        assertTrue(TokenScope.ADMIN in exchangedScopes(fresh(f.adminUser)))
    }

    @Test
    fun `turning the organization setting off wins over the user setting at once`() = suspendTest {
        orgAllows(true)
        identity.setAgentAdmin(f.admin, true)
        orgAllows(false)
        assertFalse(TokenScope.ADMIN in exchangedScopes(fresh(f.adminUser)))
    }

    @Test
    fun `members cannot opt in and anyone can opt out`() = suspendTest {
        orgAllows(true)
        assertFailsWith<Forbidden> { identity.setAgentAdmin(f.member, true) }
        assertFalse(identity.setAgentAdmin(f.member, false).allowAgentAdmin)
    }

    @Test
    fun `an agent cannot change the setting on behalf of the user`() = suspendTest {
        orgAllows(true)
        val obo = identity.authenticate(identity.exchange(f.admin, agent(), java.time.Duration.ofMinutes(5)))
        assertTrue(obo.isDelegated)
        assertFailsWith<Forbidden> { identity.setAgentAdmin(obo, true) }
        assertFalse(fresh(f.adminUser).allowAgentAdmin)
    }
}
