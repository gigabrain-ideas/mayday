package mayday.audit.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** An administrator checks that the audit stream arrives at its destinations. */
@ComponentTest
class AuditStatusTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val audit: AuditQueries,
    ) {
        @Test
        fun `an administrator reads the state of each audit destination and a team lead does not`() =
            suspendTest {
                assertEquals(listOf("recording"), asCaller(f.admin) { audit.status() }.stats.sinks.map { it.name })
                assertFailsWith<Forbidden> { asCaller(f.lead) { audit.status() } }
            }
    }
