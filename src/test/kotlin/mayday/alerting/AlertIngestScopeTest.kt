package mayday.alerting

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import mayday.ComponentTest
import mayday.Fixture
import mayday.identity.domain.model.TokenScope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.identity.ports.primary.Identity
import mayday.incidents.ports.primary.Incidents
import mayday.alerting.ports.primary.Alerts
import mayday.alerting.domain.model.AlertSignal

/** A token that only sends alerts can send them only for the teams of its owner. */
@ComponentTest
class AlertIngestScopeTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var incidents: Incidents

    @Test
    fun `an ingest token cannot send alerts for a team its owner is not in`() = suspendTest {
        val tok = identity.issueToken(f.member, "alertmanager", setOf(TokenScope.ALERTS_INGEST), null)
        val p = identity.authenticate(tok.secret)
        assertFalse(f.memberUser.teams.containsKey(f.other.id))
        alerts.ingest(p, AlertSignal("Own team", Severity.SEV3, "checkout"))
        assertFailsWith<Forbidden> { alerts.ingest(p, AlertSignal("Fake SEV1", Severity.SEV1, "sre")) }
    }
}
