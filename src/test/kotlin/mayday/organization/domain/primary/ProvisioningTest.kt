package mayday.organization.domain.primary

import kotlinx.coroutines.runBlocking
import mayday.AppSettings
import mayday.ComponentTest
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.eventually
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.GroupEdit
import mayday.organization.domain.model.GroupFilter
import mayday.organization.domain.model.GroupSyncSettings
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.model.UserFilter
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.Provisioning
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.TeamMembershipListener
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.GroupSync
import mayday.organization.domain.services.ProvisioningService
import mayday.organization.domain.services.TeamDirectory
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.io.IOException
import java.time.Clock
import java.util.UUID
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
        private val teamDirectory: TeamDirectory,
        private val provisioning: Provisioning,
        private val users: UserRepository,
        private val groups: GroupRepository,
        private val syncSettings: GroupSyncSettings,
        private val membership: TeamMembershipListener,
        private val clock: Clock,
        private val app: AppSettings,
        private val audit: AuditTrail,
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

        private fun provisioningOver(
            users: UserRepository = this.users,
            groups: GroupRepository = this.groups,
        ) = ProvisioningService(users, groups, teamDirectory, syncOver(users), clock, audit, app)

        private fun syncOver(users: UserRepository) = GroupSync(users, teamDirectory, syncSettings, audit, membership)

        /** The store loses its connection once, at save number [save] of user [id]. */
        private fun failsOnceAt(
            id: UUID,
            save: Int = 1,
        ): UserRepository =
            object : UserRepository by users {
                private var saves = 0

                override suspend fun save(user: User) {
                    if (user.id == id && ++saves == save) throw IOException("connection lost")
                    users.save(user)
                }
            }

        @Test
        fun `the identity provider changes a group while it adds a person and the person stays in the team`() =
            suspendTest {
                val ana = provision("ana@example.com")
                val ben = provision("ben@example.com")
                val changes =
                    mapOf(
                        emptyList<GroupEdit>() to setOf(ana.id),
                        listOf(GroupEdit.AddMembers(setOf(ben.id))) to setOf(ana.id, ben.id),
                        listOf(GroupEdit.RemoveMembers(setOf(ana.id))) to emptySet(),
                    )
                changes.entries.forEachIndexed { i, (memberEdits, expected) ->
                    val g = asCaller(scim) { provisioning.createGroup("SRE $i", "sre-guid-$i", setOf(ana.id)) }
                    val team = directory.teams().single { g.key in it.memberGroups }
                    val cleo = provision("cleo$i@example.com")
                    val addsCleoMeanwhile =
                        object : GroupRepository by groups {
                            override suspend fun save(group: DirectoryGroup) {
                                asCaller(scim) { provisioning.changeGroup(g.id, listOf(GroupEdit.AddMembers(setOf(cleo.id)))) }
                                groups.save(group)
                            }
                        }
                    asCaller(scim) {
                        provisioningOver(groups = addsCleoMeanwhile)
                            .changeGroup(g.id, listOf(GroupEdit.Rename("Reliability $i")) + memberEdits)
                    }
                    assertEquals(expected + cleo.id, membersOf(g), "$memberEdits")
                    assertEquals(TeamRole.MEMBER, users.get(cleo.id)!!.teams[team.id], "$memberEdits")
                }
            }

        @Test
        fun `the store fails while the identity provider renames a group, and the repeated rename keeps all members`() =
            suspendTest {
                val ana = provision("ana@example.com")
                val ben = provision("ben@example.com")
                val g = asCaller(scim) { provisioning.createGroup("SRE", null, setOf(ana.id, ben.id)) }
                val last = asCaller(scim) { provisioning.members(g) }.last()
                val unstable = provisioningOver(users = failsOnceAt(last.id))
                assertFailsWith<IOException> { asCaller(scim) { unstable.changeGroup(g.id, listOf(GroupEdit.Rename("Reliability"))) } }
                asCaller(scim) { unstable.changeGroup(g.id, listOf(GroupEdit.Rename("Reliability"))) }
                assertEquals(setOf(ana.id, ben.id), membersOf(g))
            }

        @Test
        fun `the store fails while the identity provider empties a group, and after the repeated request nobody keeps the team role`() =
            suspendTest {
                val ana = provision("ana@example.com")
                val ben = provision("ben@example.com")
                val g = asCaller(scim) { provisioning.createGroup("SRE", "sre-guid", setOf(ana.id, ben.id)) }
                val last = asCaller(scim) { provisioning.members(g) }.last()
                val unstable = provisioningOver(users = failsOnceAt(last.id))
                assertFailsWith<IOException> { asCaller(scim) { unstable.changeGroup(g.id, listOf(GroupEdit.ReplaceMembers(emptySet()))) } }
                asCaller(scim) { unstable.changeGroup(g.id, listOf(GroupEdit.ReplaceMembers(emptySet()))) }
                assertEquals(emptySet(), membersOf(g))
                assertEquals(
                    emptyMap(),
                    listOf(ana, ben).associate { it.email to users.get(it.id)!!.teams }.filterValues { it.isNotEmpty() },
                )
            }

        @Test
        fun `the store fails while a person with a new group signs in, and after the next sign-in the person has the team role`() =
            suspendTest {
                val ana = identity.upsertSso("idp|ana", "ana@example.com", "Ana")
                val unstable = syncOver(failsOnceAt(ana.id, save = 2))
                try {
                    unstable.signedIn(ana, setOf("sre"))
                } catch (_: IOException) {
                    // The person signs in again.
                }
                unstable.signedIn(users.get(ana.id)!!, setOf("sre"))
                assertEquals(mapOf(directory.teams().single().id to TeamRole.MEMBER), users.get(ana.id)!!.teams)
            }

        @Test
        fun `the identity provider links a user to another externalId and the audit log shows the change`() =
            suspendTest {
                val ana = provision("ana@example.com", "ext-ana")
                asCaller(scim) { provisioning.updateUser(ana.id, ProvisionedUser("ana@example.com", "ana", externalId = "ext-new")) }
                assertEquals("ext-new", users.get(ana.id)!!.scimExternalId)
                eventually(message = "no user.updated record for the new externalId") {
                    auditSink.records.any {
                        it.action == "user.updated" && it.target?.id == ana.id.toString() &&
                            it.details == mapOf("scimExternalId" to "ext-new")
                    }
                }
            }

        @Test
        fun `the identity provider deactivates a user whose externalId an earlier version also gave to another user`() =
            suspendTest {
                val ana = provision("ana@example.com", "ext-ana")
                val ben = provision("ben@example.com", "ext-ben")
                val sharedExternalId =
                    object : UserRepository by users {
                        override suspend fun byScimExternalId(externalId: String) = users.get(ben.id)
                    }
                val deactivated = ProvisionedUser("ana@example.com", "ana", active = false, externalId = "ext-ana")
                asCaller(scim) { provisioningOver(users = sharedExternalId).updateUser(ana.id, deactivated) }
                assertEquals(true, users.get(ana.id)!!.disabled)
            }
    }
