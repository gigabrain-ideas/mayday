package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.secondary.inmemory.UserStoreOutage
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** A database outage during sign-in is "try again", never "signed out": browsers stop retrying on unauthenticated. */
@ComponentTest
@Import(UserStoreOutage::class)
class SignInOutageTest
    @Autowired
    constructor(
        private val identity: Identity,
        private val outage: UserStoreOutage,
    ) {
        @Test
        fun `a sign-in whose user cannot be read because the database is down is unavailable`() =
            suspendTest {
                identity.upsertSso("sub-1", "ana@example.com", "Ana", null, true)
                outage.down = true
                assertFailsWith<Unavailable> { identity.upsertSso("sub-1", "ana@example.com", "Ana", null, true) }
            }
    }
