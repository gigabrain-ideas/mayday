package mayday.identity.domain.primary

import kotlin.test.Test
import kotlin.test.assertFailsWith
import mayday.ComponentTest
import mayday.identity.domain.primary.Identity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import mayday.identity.domain.secondary.inmemory.UserStoreOutage

/** A database outage during sign-in is "try again", never "signed out": browsers stop retrying on unauthenticated. */
@ComponentTest
@Import(UserStoreOutage::class)
class SignInOutageTest {
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var outage: UserStoreOutage

    @Test
    fun `a sign-in whose user cannot be read because the database is down is unavailable`() = suspendTest {
        identity.upsertSso("sub-1", "ana@example.com", "Ana", null, true)
        outage.down = true
        assertFailsWith<Unavailable> { identity.upsertSso("sub-1", "ana@example.com", "Ana", null, true) }
    }
}
