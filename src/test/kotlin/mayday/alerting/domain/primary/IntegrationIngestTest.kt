package mayday.alerting.domain.primary

import kotlinx.coroutines.runBlocking
import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.SignIns
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * An integration (Grafana, Alertmanager, a monitored app) signs in with its own OAuth client credentials and only the alert scope.
 * It is a machine identity: it sends alerts for any team and never becomes a person in Mayday.
 */
@ComponentTest
class IntegrationIngestTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val identity: Identity,
    ) {
        private lateinit var integration: Principal
        private var accountsBefore = 0L

        @BeforeEach
        fun signIn() =
            runBlocking {
                accountsBefore = f.users.count()
                integration = identity.signIn(SignIns.serviceAccount(CLIENT, Principal.INTEGRATION))
            }

        @Test
        fun `an integration sends alerts for any team`() =
            suspendTest {
                asCaller(integration) { alerts.ingest(AlertSignal("Checkout is slow", Severity.SEV2, listOf(f.team.alertLabel))) }
                asCaller(integration) { alerts.ingest(AlertSignal("Node down", Severity.SEV1, listOf(f.other.alertLabel))) }
            }

        @Test
        fun `an integration is a machine identity named by its client`() {
            assertEquals(ActorKind.INTEGRATION, integration.actor.kind)
            assertEquals(CLIENT, integration.actor.ref)
            assertNull(integration.user)
            assertEquals(accountsBefore, runBlocking { f.users.count() }, "an integration creates no account")
        }

        @Test
        fun `an integration only sends alerts`() {
            assertEquals(Principal.INTEGRATION, integration.scopes)
        }

        @Test
        fun `a service account with more scopes than the alert scope is no integration`() =
            suspendTest {
                val p = identity.signIn(SignIns.serviceAccount(CLIENT, Principal.INTEGRATION + TokenScope.READ, "ops-bot@example.com"))
                assertEquals(ActorKind.USER, p.actor.kind)
            }

        @Test
        fun `a personal ingest token keeps the limit to the teams of its owner`() =
            suspendTest {
                val p = identity.signIn(SignIns.of(f.memberUser, Principal.INTEGRATION))
                asCaller(p) { alerts.ingest(AlertSignal("Own team", Severity.SEV3, listOf(f.team.alertLabel))) }
                assertFailsWith<Forbidden> {
                    asCaller(
                        p,
                    ) { alerts.ingest(AlertSignal("Fake SEV1", Severity.SEV1, listOf(f.other.alertLabel))) }
                }
            }

        private companion object {
            const val CLIENT = "grafana"
        }
    }
