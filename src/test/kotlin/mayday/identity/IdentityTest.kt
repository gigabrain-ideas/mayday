package mayday.identity

import mayday.agents.ports.primary.Agents
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.agents.ports.secondary.ToolCatalog
import mayday.alerting.ports.primary.Alerts
import mayday.incidents.ports.primary.Incidents
import mayday.infrastructure.tools.MaydayTools
import mayday.identity.ports.primary.Identity
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.TokenScope

@ComponentTest
class IdentityTest {
    @Autowired private lateinit var agents: Agents
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var incidents: Incidents
    @Autowired private lateinit var maydayTools: MaydayTools
    @Autowired private lateinit var tools: ToolCatalog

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
