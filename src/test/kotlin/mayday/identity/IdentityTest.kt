package mayday.identity

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.AgentAction
import mayday.agents.AgentInput
import mayday.agents.Delivery
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest

@ComponentTest
class IdentityTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog

    @Test
    fun `api tokens authenticate with their scopes and can be revoked`() = suspendTest {
        val t = identity.issueToken(f.member, "cli", setOf(TokenScope.READ, TokenScope.ADMIN), null)
        val p = identity.authenticate(t.secret)
        assertEquals(f.memberUser.id, p.user!!.id)
        assertEquals(setOf(TokenScope.READ), p.scopes, "non-admins cannot get the admin scope")
        identity.revokeToken(f.member, t.token.id)
        assertFailsWith<Unauthenticated> { identity.authenticate(t.secret) }
    }

    @Test
    fun `delegated tokens carry the user identity and the agent as actor`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Bot", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE), role = OrgRole.VIEWER))
        val agentPrincipal = identity.authenticate(creds.token!!.secret)
        assertTrue(agentPrincipal.isAgent)
        val subject = identity.principalForUser(f.memberUser)
        val obo = identity.exchange(subject, agentPrincipal, Duration.ofMinutes(5))
        val p = identity.authenticate(obo)
        assertTrue(p.isDelegated)
        assertEquals(f.memberUser.id, p.user!!.id)
        assertEquals(ActorKind.AGENT, p.actor.kind)
        assertEquals(OrgRole.MEMBER, p.role, "the user's RBAC applies, not the agent's")
        assertFailsWith<Forbidden> { identity.exchange(agentPrincipal, agentPrincipal, Duration.ofMinutes(5)) }
    }

    @Test
    fun `tampered or foreign tokens are rejected`() = suspendTest {
        assertFailsWith<Unauthenticated> { identity.authenticate("mdy_nope") }
        assertFailsWith<Unauthenticated> { identity.authenticate("a.b.c") }
    }
}
