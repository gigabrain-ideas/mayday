package mayday.organization.domain.primary

import kotlinx.coroutines.runBlocking
import mayday.ComponentTest
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.Provisioning
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** SCIM provisioning drives users, teams and team membership. */
@ComponentTest
@TestPropertySource(properties = ["mayday.admin-emails=admin@example.com", "mayday.groups.auto-create=true"])
class ProvisioningTest
    @Autowired
    constructor(
        private val identity: Identity,
        private val directory: Organization,
        private val provisioning: Provisioning,
        private val users: UserRepository,
    ) {
        private val admin by lazy { runBlocking { identity.upsertSso("idp|admin", "admin@example.com", "Admin") } }
        private val scim by lazy {
            runBlocking {
                admin
                identity.signIn(SignIns.person("idp|admin", "admin@example.com", "Admin", scopes = setOf(TokenScope.SCIM)))
            }
        }

        @Test
        fun `a team made from a sign-in group id gets the SCIM display name later`() =
            suspendTest {
                identity.upsertSso("idp|u", "u@example.com", "U", setOf("77aa-guid"))
                assertEquals("77aa-guid", directory.teams().single().name)
                asCaller(scim) { provisioning.createGroup("Identity", "77aa-guid", emptySet()) }
                assertEquals("Identity", directory.teams().single().name)
            }

        @Test
        fun `a changed group key moves the members and the team links`() =
            suspendTest {
                val ana = asCaller(scim) { provisioning.createUser(ProvisionedUser("ana@example.com", "Ana")) }
                val g = asCaller(scim) { provisioning.createGroup("SRE", null, setOf(ana.id)) }
                asCaller(scim) { provisioning.updateGroup(g.id, "SRE", "new-guid") }
                val team = directory.teams().single()
                assertEquals(setOf("new-guid"), team.memberGroups)
                assertEquals(setOf("new-guid"), users.get(ana.id)!!.scimGroups)
                assertNotNull(users.get(ana.id)!!.teams[team.id])
            }
    }
