package mayday.identity

import kotlin.test.Test
import kotlin.test.assertFailsWith
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest

/** SSO sign-in finds an account by its identity; an email alone links only an account that never signed in, and only when verified. */
@ComponentTest
class SsoAccountLinkTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService

    @Test
    fun `a verified email links an account that never signed in`() = suspendTest {
        val u = identity.upsertSso("idp|member", "member@example.com", "Member", emailVerified = true)
        kotlin.test.assertEquals(f.memberUser.id, u.id)
        kotlin.test.assertEquals("idp|member", u.externalId)
    }

    @Test
    fun `an unverified email does not link an existing account`() = suspendTest {
        assertFailsWith<Forbidden> { identity.upsertSso("idp|eve", "admin@example.com", "Eve") }
        kotlin.test.assertNull(f.store.users.get(f.adminUser.id)!!.externalId)
    }

    @Test
    fun `another identity with the same verified email cannot take over a linked account`() = suspendTest {
        identity.upsertSso("idp|admin", "admin@example.com", "Admin", emailVerified = true)
        assertFailsWith<Forbidden> { identity.upsertSso("other-idp|admin", "admin@example.com", "Admin", emailVerified = true) }
        kotlin.test.assertEquals("idp|admin", f.store.users.get(f.adminUser.id)!!.externalId)
        kotlin.test.assertEquals(f.adminUser.id, identity.upsertSso("idp|admin", "admin@example.com", "Admin").id, "the linked identity signs in")
    }
}
