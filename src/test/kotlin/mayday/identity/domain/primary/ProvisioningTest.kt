package mayday.identity.domain.primary

import kotlinx.coroutines.runBlocking
import mayday.ComponentTest
import mayday.directory.domain.primary.Directory
import mayday.identity.domain.model.ProvisionedUser
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.primary.Identity
import mayday.identity.domain.primary.Provisioning
import mayday.identity.domain.secondary.UserRepository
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
class ProvisioningTest {
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var directory: Directory
    @Autowired private lateinit var provisioning: Provisioning
    @Autowired private lateinit var users: UserRepository
    private val admin by lazy { runBlocking { identity.upsertSso("idp|admin", "admin@example.com", "Admin") } }
    private val scim by lazy {
        runBlocking { admin; identity.signIn(SignIns.person("idp|admin", "admin@example.com", "Admin", scopes = setOf(TokenScope.SCIM))) }
    }

    @Test
    fun `SCIM groups become teams with a readable name and SCIM membership drives team membership`() = suspendTest {
        val ana = provisioning.createUser(scim, ProvisionedUser("ana@example.com", "Ana", externalId = "e-ana"))
        val g = provisioning.createGroup(scim, "Payments On-call", "0b5e-guid", setOf(ana.id))
        val team = directory.teams().single()
        assertEquals("Payments On-call", team.name)
        assertEquals(setOf("0b5e-guid"), team.memberGroups)
        assertEquals(TeamRole.MEMBER, users.get(ana.id)!!.teams[team.id])
        provisioning.changeMembers(scim, g.id, remove = setOf(ana.id))
        assertNull(users.get(ana.id)!!.teams[team.id])
    }

    @Test
    fun `a team made from a sign-in group id gets the SCIM display name later`() = suspendTest {
        identity.upsertSso("idp|u", "u@example.com", "U", setOf("77aa-guid"))
        assertEquals("77aa-guid", directory.teams().single().name)
        provisioning.createGroup(scim, "Identity", "77aa-guid", emptySet())
        assertEquals("Identity", directory.teams().single().name)
    }

    @Test
    fun `a changed group key moves the members and the team links`() = suspendTest {
        val ana = provisioning.createUser(scim, ProvisionedUser("ana@example.com", "Ana"))
        val g = provisioning.createGroup(scim, "SRE", null, setOf(ana.id))
        provisioning.updateGroup(scim, g.id, "SRE", "new-guid")
        val team = directory.teams().single()
        assertEquals(setOf("new-guid"), team.memberGroups)
        assertEquals(setOf("new-guid"), users.get(ana.id)!!.scimGroups)
        assertNotNull(users.get(ana.id)!!.teams[team.id])
    }

    @Test
    fun `deprovisioning disables the user and removes their group memberships`() = suspendTest {
        val ana = provisioning.createUser(scim, ProvisionedUser("ana@example.com", "Ana"))
        provisioning.createGroup(scim, "SRE", null, setOf(ana.id))
        provisioning.deleteUser(scim, ana.id)
        val after = users.get(ana.id)!!
        assertTrue(after.disabled)
        assertTrue(after.teams.isEmpty())
    }

    @Test
    fun `only an administrator token with the SCIM scope provisions`() = suspendTest {
        val full = identity.principalForUser(admin, setOf(TokenScope.READ, TokenScope.WRITE, TokenScope.ADMIN))
        assertFailsWith<Forbidden> { provisioning.createUser(full, ProvisionedUser("x@example.com", "X")) }
        val member = identity.signIn(SignIns.person("idp|m", "m@example.com", "M", scopes = setOf(TokenScope.SCIM)))
        assertFailsWith<Forbidden>("members cannot provision") { provisioning.createUser(member, ProvisionedUser("y@example.com", "Y")) }
        assertFailsWith<Conflict> { provisioning.createUser(scim, ProvisionedUser("admin@example.com", "Again")) }
        assertFailsWith<Conflict> { provisioning.updateUser(scim, admin.id, ProvisionedUser("admin@example.com", "Admin", active = false)) }
    }
}
