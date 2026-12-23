package mayday.organization.domain.primary

import kotlinx.coroutines.runBlocking
import mayday.ComponentTest
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.eventually
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.GroupEdit
import mayday.organization.domain.model.GroupFilter
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.UserFilter
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.Provisioning
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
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
        private val auditSink: RecordingSink,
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
                asCaller(scim) { provisioning.changeGroup(g.id, listOf(GroupEdit.SetExternalId("new-guid"))) }
                val team = directory.teams().single()
                assertEquals(setOf("new-guid"), team.memberGroups)
                assertEquals(setOf("new-guid"), users.get(ana.id)!!.scimGroups)
                assertNotNull(users.get(ana.id)!!.teams[team.id])
            }

        private suspend fun provision(
            email: String,
            externalId: String? = null,
        ) = asCaller(scim) { provisioning.createUser(ProvisionedUser(email, email.substringBefore('@'), externalId = externalId)) }

        private suspend fun membersOf(group: DirectoryGroup) =
            asCaller(scim) { provisioning.members(provisioning.group(group.id)) }.map { it.id }.toSet()

        @Test
        fun `the identity provider changes a group in steps and the steps apply in their order`() =
            suspendTest {
                val ana = provision("ana@example.com")
                val ben = provision("ben@example.com")
                val g = asCaller(scim) { provisioning.createGroup("SRE", "sre-guid", setOf(ana.id)) }
                val team = directory.teams().single()
                asCaller(scim) {
                    provisioning.changeGroup(
                        g.id,
                        listOf(
                            GroupEdit.AddMembers(setOf(ben.id)),
                            GroupEdit.ReplaceMembers(emptySet()),
                            GroupEdit.AddMembers(setOf(ana.id, ben.id)),
                            GroupEdit.RemoveMembers(setOf(ana.id)),
                            GroupEdit.Rename("Reliability"),
                        ),
                    )
                }
                assertEquals(setOf(ben.id), membersOf(g))
                assertEquals("Reliability", asCaller(scim) { provisioning.group(g.id) }.displayName)
                assertNull(users.get(ana.id)!!.teams[team.id])
                assertEquals(TeamRole.MEMBER, users.get(ben.id)!!.teams[team.id])
            }

        @Test
        fun `the identity provider sends a group change with one refused step and nothing of the group changes`() =
            suspendTest {
                val ana = provision("ana@example.com")
                val g = asCaller(scim) { provisioning.createGroup("SRE", "sre-guid", setOf(ana.id)) }
                asCaller(scim) { provisioning.createGroup("Payments", "payments-guid", emptySet()) }
                val teams = directory.teams().toSet()
                val first = listOf(GroupEdit.Rename("Reliability"), GroupEdit.ReplaceMembers(emptySet()))
                assertFailsWith<Invalid> {
                    asCaller(scim) { provisioning.changeGroup(g.id, first + GroupEdit.AddMembers(setOf(Ids.new()))) }
                }
                assertFailsWith<Invalid> {
                    asCaller(scim) { provisioning.changeGroup(g.id, first + GroupEdit.ReplaceMembers(setOf(Ids.new()))) }
                }
                assertFailsWith<Invalid> { asCaller(scim) { provisioning.changeGroup(g.id, first + GroupEdit.Rename(" ")) } }
                assertFailsWith<Conflict> {
                    asCaller(scim) { provisioning.changeGroup(g.id, first + GroupEdit.SetExternalId("payments-guid")) }
                }
                assertEquals(g, asCaller(scim) { provisioning.group(g.id) })
                assertEquals(setOf(ana.id), membersOf(g))
                assertEquals(teams, directory.teams().toSet())
            }

        @Test
        fun `the identity provider creates a group with an unknown member and Mayday creates no group and no team`() =
            suspendTest {
                assertFailsWith<Invalid> { asCaller(scim) { provisioning.createGroup("SRE", null, setOf(Ids.new())) } }
                assertEquals(0, asCaller(scim) { provisioning.groups(null, 1, 10) }.total)
                assertTrue(directory.teams().isEmpty())
            }

        @Test
        fun `a userName that is an email address is the account email, and any other userName gives way to the primary email`() =
            suspendTest {
                asCaller(scim) {
                    val upn = provisioning.createUser(ProvisionedUser("Ana@corp.example.com", "Ana", primaryEmail = "ana@example.com"))
                    assertEquals("ana@corp.example.com", upn.email)
                    val login = provisioning.createUser(ProvisionedUser("ben", "Ben", primaryEmail = "ben@example.com"))
                    assertEquals("ben@example.com", login.email)
                    assertFailsWith<Invalid> { provisioning.createUser(ProvisionedUser("cleo", "Cleo")) }
                }
            }

        @Test
        fun `the identity provider reuses an email or an externalId of another user and gets a conflict`() =
            suspendTest {
                val ana = provision("ana@example.com", "ext-ana")
                val ben = provision("ben@example.com", "ext-ben")
                assertEquals("A user with this email exists", assertFailsWith<Conflict> { provision("ana@example.com") }.message)
                val taken = assertFailsWith<Conflict> { provision("cleo@example.com", "ext-ana") }
                assertEquals("A user with this externalId exists", taken.message)
                asCaller(scim) {
                    assertFailsWith<Conflict> { provisioning.updateUser(ben.id, ProvisionedUser("ana@example.com", "Ben")) }
                    assertFailsWith<Conflict> {
                        provisioning.updateUser(ben.id, ProvisionedUser("ben@example.com", "Ben", externalId = "ext-ana"))
                    }
                    assertEquals(ben, provisioning.user(ben.id))
                    val renamed = provisioning.updateUser(ana.id, ProvisionedUser("ana@example.com", "Ana R.", externalId = "ext-ana"))
                    assertEquals("Ana R.", renamed.name)
                }
            }

        @Test
        fun `the identity provider finds users and groups by the attributes that it knows`() =
            suspendTest {
                val ana = provision("ana@example.com", "ext-ana")
                provision("ben@example.com", "ext-ben")
                asCaller(scim) {
                    val sre = provisioning.createGroup("SRE", "sre-guid", emptySet())
                    provisioning.createGroup("Payments", "payments-guid", emptySet())
                    for (f in listOf(UserFilter.ByEmail("ANA@example.com"), UserFilter.ByExternalId("ext-ana"), UserFilter.ById(ana.id))) {
                        assertEquals(listOf(ana), provisioning.users(f, 1, 10).items)
                    }
                    assertEquals(0, provisioning.users(UserFilter.ByExternalId("missing"), 1, 10).total)
                    for (f in listOf(GroupFilter.ByDisplayName("SRE"), GroupFilter.ByExternalId("sre-guid"), GroupFilter.ById(sre.id))) {
                        assertEquals(listOf(sre), provisioning.groups(f, 1, 10).items)
                    }
                }
            }

        @Test
        fun `an administrator token with no SCIM scope cannot read the members of a group`() =
            suspendTest {
                val ana = provision("ana@example.com")
                val g = asCaller(scim) { provisioning.createGroup("SRE", null, setOf(ana.id)) }
                val noScim = identity.signIn(SignIns.person("idp|admin", "admin@example.com", "Admin", scopes = setOf(TokenScope.ADMIN)))
                assertFailsWith<Forbidden> { asCaller(noScim) { provisioning.members(g) } }
                assertEquals(listOf(ana.id), asCaller(scim) { provisioning.members(g) }.map { it.id })
            }

        @Test
        fun `the audit log shows who created, changed and deactivated a user through SCIM`() =
            suspendTest {
                val ana = provision("ana@example.com")
                asCaller(scim) {
                    provisioning.updateUser(ana.id, ProvisionedUser("ana@new.example.com", "Ana R."))
                    provisioning.updateUser(ana.id, ProvisionedUser("ana@new.example.com", "Ana R."))
                    provisioning.updateUser(ana.id, ProvisionedUser("ana@new.example.com", "Ana R.", active = false))
                    provisioning.updateUser(ana.id, ProvisionedUser("ana@new.example.com", "Ana R."))
                    provisioning.deleteUser(ana.id)
                }

                fun records() = auditSink.records.filter { it.target?.id == ana.id.toString() }
                eventually { records().size >= 5 }
                assertEquals(
                    listOf(
                        "user.created" to mapOf("email" to "ana@example.com", "role" to "MEMBER"),
                        "user.updated" to mapOf("email" to "ana@new.example.com", "name" to "Ana R."),
                        "user.updated" to mapOf("disabled" to "true"),
                        "user.updated" to mapOf("disabled" to "false"),
                        "user.updated" to mapOf("disabled" to "true"),
                    ),
                    records().map { it.action to it.details },
                )
                assertEquals(setOf(admin.id.toString()), records().map { it.actor.id }.toSet())
            }
    }
