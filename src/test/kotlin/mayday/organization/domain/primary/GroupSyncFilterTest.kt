package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import kotlin.test.Test
import kotlin.test.assertEquals

/** Only sign-in groups that match the filter create teams. */
@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.admin-emails=admin@example.com",
        "mayday.groups.auto-create=true",
        "mayday.groups.filter=^oncall-",
    ],
)
class GroupSyncFilterTest
    @Autowired
    constructor(
        private val identity: Identity,
        private val directory: Organization,
    ) {
        @Test
        fun `unknown groups keep the membership and groups outside the filter create no team`() =
            suspendTest {
                val u = identity.upsertSso("idp|u", "u@example.com", "U", setOf("oncall-sre", "all-staff"))
                val team = directory.teams().single()
                assertEquals("oncall-sre", team.alertLabel)
                val same = identity.upsertSso("idp|u", "u@example.com", "U", null)
                assertEquals(u.teams, same.teams)
            }
    }
