package mayday.alerting.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.signInAs
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** A token that only sends alerts can send them only for the teams of its owner. */
@ComponentTest
class AlertIngestScopeTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
    ) {
        @Test
        fun `an ingest token cannot send alerts for a team its owner is not in`() =
            suspendTest {
                val p = identity.signInAs(f.memberUser, setOf(TokenScope.ALERTS_INGEST))
                assertFalse(f.memberUser.teams.containsKey(f.other.id))
                asCaller(p) { alerts.ingest(AlertSignal("Own team", Severity.SEV3, listOf("checkout"))) }
                assertFailsWith<Forbidden> { asCaller(p) { alerts.ingest(AlertSignal("Fake SEV1", Severity.SEV1, listOf("sre"))) } }
            }
    }
