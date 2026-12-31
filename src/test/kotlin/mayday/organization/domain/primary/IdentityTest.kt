package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.ToolCalls
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Unauthenticated
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class IdentityTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val clock: TestClock,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
        private val maydayTools: MaydayTools,
        private val tools: ToolCalls,
    ) {
        @Test
        fun `a person signs in with the scopes of the token and the verified email links the account`() =
            suspendTest {
                val p = identity.signIn(SignIns.of(f.memberUser, setOf(TokenScope.READ)))
                assertEquals(f.memberUser.id, p.user!!.id)
                assertEquals(setOf(TokenScope.READ), p.scopes)
                assertEquals(ActorKind.USER, p.actor.kind)
                assertEquals(p.user!!.id, identity.signIn(SignIns.of(f.memberUser)).user!!.id, "the next sign-in finds the linked account")
            }

        @Test
        fun `an agent signs in with its client, and a person who signs in through the agent's client acts through the agent`() =
            suspendTest {
                val creds =
                    asCaller(f.admin) {
                        agents.create(
                            AgentInput(
                                "Bot",
                                delivery = Delivery.PULL,
                                actions = setOf(AgentAction.ANALYZE),
                                role = OrgRole.VIEWER,
                                clientId = "bot",
                            ),
                        )
                    }
                val agentPrincipal = identity.agentSignIn(creds.agent)
                assertTrue(agentPrincipal.isAgent)
                val p = identity.signIn(SignIns.of(f.memberUser, client = "bot"))
                assertTrue(p.isDelegated)
                assertEquals(f.memberUser.id, p.user!!.id)
                assertEquals(ActorKind.AGENT, p.actor.kind)
                assertEquals(OrgRole.MEMBER, p.role, "the user's RBAC applies, not the agent's")
                assertTrue(TokenScope.SCIM !in p.scopes)
            }

        @Test
        fun `a token without an email or of a disabled agent signs nobody in`() =
            suspendTest {
                assertFailsWith<Unauthenticated> { identity.signIn(SignIns.person("idp|x", null)) }
                val creds =
                    asCaller(
                        f.admin,
                    ) { agents.create(AgentInput("Bot", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE), clientId = "bot")) }
                asCaller(f.admin) {
                    agents.update(
                        creds.agent.id,
                        AgentInput(
                            "Bot",
                            delivery = Delivery.PULL,
                            actions = setOf(AgentAction.ANALYZE),
                            clientId = "bot",
                            enabled = false,
                        ),
                    )
                }
                assertFailsWith<Unauthenticated> { identity.agentSignIn(creds.agent) }
            }

        @Test
        fun `an administrator keeps their own administrator access and another administrator removes it`() =
            suspendTest {
                val id = f.adminUser.id
                assertFailsWith<Conflict> { asCaller(f.admin) { identity.updateUser(id, role = OrgRole.MEMBER) } }
                assertFailsWith<Conflict> { asCaller(f.admin) { identity.updateUser(id, disabled = true) } }
                assertEquals("New name", asCaller(f.admin) { identity.updateUser(id, name = "New name") }.name)
                val second = asCaller(f.admin) { identity.createUser("second-admin@example.com", "Second", OrgRole.ADMIN) }
                assertEquals(
                    OrgRole.MEMBER,
                    asCaller(identity.principalForUser(second)) { identity.updateUser(id, role = OrgRole.MEMBER) }.orgRole,
                )
            }

        @Test
        fun `a viewer finds people by name or by id and a token with no read scope finds nobody`() =
            suspendTest {
                val lead = f.teamAdminUser
                assertEquals(listOf(lead), asCaller(f.viewer) { identity.list("lead@", null, 50) }.items)
                assertEquals(listOf(lead), asCaller(f.viewer) { identity.list(null, null, 50, listOf(lead.id)) }.items)
                val writeOnly = identity.principalForUser(f.adminUser, setOf(TokenScope.WRITE, TokenScope.ADMIN))
                assertFailsWith<Forbidden> { asCaller(writeOnly) { identity.list("lead@", null, 50) } }
                assertFailsWith<Forbidden> { asCaller(writeOnly) { identity.list(null, null, 50, listOf(lead.id)) } }
            }

        @Test
        fun `a person follows live events until the second that the token expires`() =
            suspendTest {
                val jwt = SignIns.of(f.viewerUser)
                val token = CallerToken(identity.signIn(jwt), jwt = jwt)
                clock.at = jwt.expiresAt!!.minusSeconds(1)
                asCaller(token) { identity.requireLiveAccess() }
                clock.at = jwt.expiresAt!!
                assertFailsWith<Unauthenticated> { asCaller(token) { identity.requireLiveAccess() } }
            }

        @Test
        fun `an administrator who comes from a chat reads and writes, but does not administer`() =
            suspendTest {
                val fromChat = identity.principalForChat(" Admin@Example.com ")
                assertEquals(f.adminUser.id, fromChat.user?.id)
                assertEquals(setOf(TokenScope.READ, TokenScope.WRITE), fromChat.scopes)
                assertFailsWith<Forbidden> { asCaller(fromChat) { identity.updateUser(f.memberUser.id, disabled = true) } }
            }

        @Test
        fun `a chat signs in nobody who has no account or a disabled one`() =
            suspendTest {
                assertFailsWith<Forbidden> { identity.principalForChat("new@example.com") }
                assertNull(f.users.byEmail("new@example.com"), "a chat creates no account")
                asCaller(f.admin) { identity.updateUser(f.memberUser.id, disabled = true) }
                assertFailsWith<Forbidden> { identity.principalForChat("member@example.com") }
            }

        @Test
        fun `a person whose token has no read scope or whose account was disabled does not follow live events`() =
            suspendTest {
                val ingest = identity.principalForUser(f.memberUser, setOf(TokenScope.ALERTS_INGEST))
                assertFailsWith<Forbidden> { asCaller(ingest) { identity.requireLiveAccess() } }
                val member = f.member
                asCaller(member) { identity.requireLiveAccess() }
                asCaller(f.admin) { identity.updateUser(f.memberUser.id, disabled = true) }
                assertFailsWith<Forbidden> { asCaller(member) { identity.requireLiveAccess() } }
            }

        @Test
        fun `an administrator deletes an agent and the agent cannot sign in and follows no more live events`() =
            suspendTest {
                val creds =
                    asCaller(f.admin) {
                        agents.create(AgentInput("Bot", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE), clientId = "bot"))
                    }
                val bot = identity.agentSignIn(creds.agent)
                asCaller(bot) { identity.requireLiveAccess() }
                asCaller(f.admin) { agents.delete(creds.agent.id) }
                assertFailsWith<Unauthenticated> { identity.agentSignIn(creds.agent) }
                assertFailsWith<Unauthenticated> { asCaller(bot) { identity.requireLiveAccess() } }
            }
    }
