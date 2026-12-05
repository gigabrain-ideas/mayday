package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When the organization stops allowing admin rights through token exchange, every opt-in ends. */
@ComponentTest
class AgentAdminOptInResetTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
    ) {
        private suspend fun org(value: String?) =
            if (value == null) {
                asCaller(f.admin) { f.policy.clear(Scope.ORG, "org", Keys.AGENT_EXCHANGE_ADMIN) }
            } else {
                asCaller(f.admin) { f.policy.set(Scope.ORG, "org", Keys.AGENT_EXCHANGE_ADMIN, value, Enforcement.NONE) }
                Unit
            }

        private suspend fun optedIn() = identity.user(f.adminUser.id).allowAgentAdmin

        @Test
        fun `turning the organization setting off clears the opt-in and it stays off when allowed again`() =
            suspendTest {
                org("true")
                asCaller(f.admin) { identity.setAgentAdmin(true) }
                org("false")
                assertFalse(optedIn())
                org("true")
                assertFalse(optedIn(), "the administrator must opt in again")
            }

        @Test
        fun `removing the organization value also clears the opt-in`() =
            suspendTest {
                org("true")
                asCaller(f.admin) { identity.setAgentAdmin(true) }
                org(null)
                assertFalse(optedIn())
            }

        @Test
        fun `other organization changes and a repeated allow keep the opt-in`() =
            suspendTest {
                org("true")
                asCaller(f.admin) { identity.setAgentAdmin(true) }
                asCaller(f.admin) { f.policy.set(Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE) }
                org("true")
                assertTrue(optedIn())
            }
    }
