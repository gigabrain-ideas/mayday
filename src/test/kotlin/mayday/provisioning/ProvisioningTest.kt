package mayday.provisioning

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mayday.identity.TeamRole
import mayday.identity.TokenScope
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest

class ProvisioningTest {
    private val setup = app(GroupSyncSettings(autoCreate = true))
    private val a = setup.first
    private val directory = setup.second
    private val admin = runBlocking { a.identity.upsertSso("idp|admin", "admin@example.com", "Admin") }
    private val scim = runBlocking {
        val t = a.identity.issueToken(a.identity.principalForUser(admin), "scim", setOf(TokenScope.SCIM), null)
        a.identity.authenticate(t.secret)
    }

    @Test
    fun `SCIM groups become teams with a readable name and SCIM membership drives team membership`() = suspendTest {
        val ana = a.provisioning.createUser(scim, ProvisionedUser("ana@example.com", "Ana", externalId = "e-ana"))
        val g = a.provisioning.createGroup(scim, "Payments On-call", "0b5e-guid", setOf(ana.id))
        val team = directory.teams().single()
        assertEquals("Payments On-call", team.name)
        assertEquals(setOf("0b5e-guid"), team.memberGroups)
        assertEquals(TeamRole.MEMBER, a.ports.users.get(ana.id)!!.teams[team.id])
        a.provisioning.changeMembers(scim, g.id, remove = setOf(ana.id))
        assertNull(a.ports.users.get(ana.id)!!.teams[team.id])
    }

    @Test
    fun `a team made from a sign-in group id gets the SCIM display name later`() = suspendTest {
        a.identity.upsertSso("idp|u", "u@example.com", "U", setOf("77aa-guid"))
        assertEquals("77aa-guid", directory.teams().single().name)
        a.provisioning.createGroup(scim, "Identity", "77aa-guid", emptySet())
        assertEquals("Identity", directory.teams().single().name)
    }

    @Test
    fun `a changed group key moves the members and the team links`() = suspendTest {
        val ana = a.provisioning.createUser(scim, ProvisionedUser("ana@example.com", "Ana"))
        val g = a.provisioning.createGroup(scim, "SRE", null, setOf(ana.id))
        a.provisioning.updateGroup(scim, g.id, "SRE", "new-guid")
        val team = directory.teams().single()
        assertEquals(setOf("new-guid"), team.memberGroups)
        assertEquals(setOf("new-guid"), a.ports.users.get(ana.id)!!.scimGroups)
        assertNotNull(a.ports.users.get(ana.id)!!.teams[team.id])
    }

    @Test
    fun `deprovisioning disables the user and removes their group memberships`() = suspendTest {
        val ana = a.provisioning.createUser(scim, ProvisionedUser("ana@example.com", "Ana"))
        a.provisioning.createGroup(scim, "SRE", null, setOf(ana.id))
        a.provisioning.deleteUser(scim, ana.id)
        val after = a.ports.users.get(ana.id)!!
        assertTrue(after.disabled)
        assertTrue(after.teams.isEmpty())
    }

    @Test
    fun `only an administrator token with the SCIM scope provisions`() = suspendTest {
        val full = a.identity.principalForUser(admin, setOf(TokenScope.READ, TokenScope.WRITE, TokenScope.ADMIN))
        assertFailsWith<Forbidden> { a.provisioning.createUser(full, ProvisionedUser("x@example.com", "X")) }
        val member = a.identity.upsertSso("idp|m", "m@example.com", "M")
        val issued = a.identity.issueToken(a.identity.principalForUser(member), "scim", setOf(TokenScope.SCIM), null)
        assertTrue(TokenScope.SCIM !in issued.token.scopes, "members cannot get the SCIM scope")
        assertFailsWith<Conflict> { a.provisioning.createUser(scim, ProvisionedUser("admin@example.com", "Again")) }
        assertFailsWith<Conflict> { a.provisioning.updateUser(scim, admin.id, ProvisionedUser("admin@example.com", "Admin", active = false)) }
    }
}
