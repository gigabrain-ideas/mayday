package mayday.adapters.auth

import kotlin.test.Test
import kotlin.test.assertFailsWith
import mayday.ComponentTest
import mayday.identity.ports.primary.Identity
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import

/**
 * A database outage during sign-in is "try again", never "signed out": browsers stop retrying on unauthenticated.
 * (A user read in the last 5 seconds comes from the identity cache and still signs in.)
 */
@ComponentTest
@Import(UserStoreOutage::class)
class AuthenticationOutageTest {
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var sessions: Sessions
    @Autowired private lateinit var auth: Authenticator
    @Autowired private lateinit var outage: UserStoreOutage

    @Test
    fun `a session whose user cannot be read because the database is down is unavailable`() = suspendTest {
        val user = identity.upsertSso("sub-1", "ana@example.com", "Ana", null, true)
        val cookie = "${Sessions.COOKIE}=${sessions.issue(user.id)}"
        outage.down = true
        assertFailsWith<Unavailable> { auth.principal(null, cookie) }
    }

    @Test
    fun `a session of a user that no longer exists is unauthenticated`() = suspendTest {
        val cookie = "${Sessions.COOKIE}=${sessions.issue("no-such-user")}"
        assertFailsWith<Unauthenticated> { auth.principal(null, cookie) }
    }
}
