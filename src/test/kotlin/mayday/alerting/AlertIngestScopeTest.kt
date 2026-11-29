package mayday.alerting

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import mayday.ComponentTest
import mayday.Fixture
import mayday.identity.TokenScope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.agents.AgentService
import mayday.identity.IdentityService
import mayday.incidents.IncidentService

/** A token that only sends alerts can send them only for the teams of its owner. */
@ComponentTest
class AlertIngestScopeTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var agents: AgentService
    @Autowired private lateinit var alerts: AlertService
    @Autowired private lateinit var identity: IdentityService
    @Autowired private lateinit var incidents: IncidentService

    @Test
    fun `an ingest token cannot send alerts for a team its owner is not in`() = suspendTest {
        val tok = identity.issueToken(f.member, "alertmanager", setOf(TokenScope.ALERTS_INGEST), null)
        val p = identity.authenticate(tok.secret)
        assertFalse(f.memberUser.teams.containsKey(f.other.id))
        alerts.ingest(p, AlertSignal("Own team", Severity.SEV3, "checkout"))
        assertFailsWith<Forbidden> { alerts.ingest(p, AlertSignal("Fake SEV1", Severity.SEV1, "sre")) }
    }
}
