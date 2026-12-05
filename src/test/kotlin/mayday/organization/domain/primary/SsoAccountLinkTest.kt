package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Identity
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** SSO sign-in finds an account by its identity; an email alone links only an account that never signed in, and only when verified. */
@ComponentTest
class SsoAccountLinkTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
    ) {
        @Test
        fun `a verified email links an account that never signed in`() =
            suspendTest {
                val u = identity.upsertSso("idp|member", "member@example.com", "Member", emailVerified = true)
                kotlin.test.assertEquals(f.memberUser.id, u.id)
                kotlin.test.assertEquals("idp|member", u.externalId)
            }

        @Test
        fun `an unverified email does not link an existing account`() =
            suspendTest {
                assertFailsWith<Forbidden> { identity.upsertSso("idp|eve", "admin@example.com", "Eve") }
                kotlin.test.assertNull(
                    f.store.users
                        .get(f.adminUser.id)!!
                        .externalId,
                )
            }

        @Test
        fun `another identity with the same verified email cannot take over a linked account`() =
            suspendTest {
                identity.upsertSso("idp|admin", "admin@example.com", "Admin", emailVerified = true)
                assertFailsWith<Forbidden> { identity.upsertSso("other-idp|admin", "admin@example.com", "Admin", emailVerified = true) }
                kotlin.test.assertEquals(
                    "idp|admin",
                    f.store.users
                        .get(f.adminUser.id)!!
                        .externalId,
                )
                kotlin.test.assertEquals(
                    f.adminUser.id,
                    identity.upsertSso("idp|admin", "admin@example.com", "Admin").id,
                    "the linked identity signs in",
                )
            }
    }
