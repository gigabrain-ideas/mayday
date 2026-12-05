package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.primary.Agents
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Token exchange keeps the admin scope only when the organization allows it and the administrator turned it on for themselves. */
@ComponentTest
class AgentAdminExchangeTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
    ) {
        /** An agent client. A person who signs in through it gets a token that the agent exchanged at the identity provider. */
        private suspend fun agentClient(): String =
            "bot-${Ids.new()}".also {
                asCaller(
                    f.admin,
                ) { agents.create(AgentInput("Bot", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE), clientId = it)) }
            }

        private suspend fun exchanged(user: User) = identity.signIn(SignIns.of(user, client = agentClient()))

        private suspend fun exchangedScopes(user: User) = exchanged(user).scopes

        private suspend fun orgAllows(allow: Boolean) =
            asCaller(f.admin) {
                f.policy.set(Scope.ORG, "org", Keys.AGENT_EXCHANGE_ADMIN, allow.toString(), Enforcement.NONE)
            }

        private suspend fun fresh(u: User) = identity.user(u.id)

        @Test
        fun `by default the exchanged token of an administrator has no admin scope`() =
            suspendTest {
                val scopes = exchangedScopes(f.adminUser)
                assertFalse(TokenScope.ADMIN in scopes)
                assertTrue(TokenScope.WRITE in scopes)
            }

        @Test
        fun `an administrator cannot opt in while the organization does not allow it`() =
            suspendTest {
                assertFailsWith<Forbidden> { asCaller(f.admin) { identity.setAgentAdmin(true) } }
                assertFalse(fresh(f.adminUser).allowAgentAdmin)
            }

        @Test
        fun `the organization setting alone does not pass the admin scope`() =
            suspendTest {
                orgAllows(true)
                assertFalse(TokenScope.ADMIN in exchangedScopes(f.adminUser))
            }

        @Test
        fun `with both settings on the exchanged token keeps the admin scope`() =
            suspendTest {
                orgAllows(true)
                asCaller(f.admin) { identity.setAgentAdmin(true) }
                assertTrue(TokenScope.ADMIN in exchangedScopes(fresh(f.adminUser)))
            }

        @Test
        fun `turning the organization setting off wins over the user setting at once`() =
            suspendTest {
                orgAllows(true)
                asCaller(f.admin) { identity.setAgentAdmin(true) }
                orgAllows(false)
                assertFalse(TokenScope.ADMIN in exchangedScopes(fresh(f.adminUser)))
            }

        @Test
        fun `members cannot opt in and anyone can opt out`() =
            suspendTest {
                orgAllows(true)
                assertFailsWith<Forbidden> { asCaller(f.member) { identity.setAgentAdmin(true) } }
                assertFalse(asCaller(f.member) { identity.setAgentAdmin(false) }.allowAgentAdmin)
            }

        @Test
        fun `an agent cannot change the setting on behalf of the user`() =
            suspendTest {
                orgAllows(true)
                val obo = exchanged(f.adminUser)
                assertTrue(obo.isDelegated)
                assertFailsWith<Forbidden> { asCaller(obo) { identity.setAgentAdmin(true) } }
                assertFalse(fresh(f.adminUser).allowAgentAdmin)
            }
    }
