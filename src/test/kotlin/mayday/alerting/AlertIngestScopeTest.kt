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

/** A token that only sends alerts can send them only for the teams of its owner. */
@ComponentTest
class AlertIngestScopeTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService

    @Test
    fun `an ingest token cannot send alerts for a team its owner is not in`() = suspendTest {
        val tok = identity.issueToken(f.member, "alertmanager", setOf(TokenScope.ALERTS_INGEST), null)
        val p = identity.authenticate(tok.secret)
        assertFalse(f.memberUser.teams.containsKey(f.other.id))
        alerts.ingest(p, AlertSignal("Own team", Severity.SEV3, "checkout"))
        assertFailsWith<Forbidden> { alerts.ingest(p, AlertSignal("Fake SEV1", Severity.SEV1, "sre")) }
    }
}
