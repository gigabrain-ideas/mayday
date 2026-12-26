package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.organization.domain.model.TeamGroups
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.OrganizationAdmin
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Without auto-create, only teams that an administrator linked follow the sign-in groups. */
@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.admin-emails=admin@example.com",
    ],
)
class GroupSyncLinkedTeamsTest
    @Autowired
    constructor(
        private val identity: Identity,
        private val directory: Organization,
        private val organization: OrganizationAdmin,
        private val users: UserRepository,
    ) {
        @Test
        fun `without auto-create only teams that an administrator linked follow the groups`() =
            suspendTest {
                val admin = identity.principalForUser(identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
                identity.upsertSso("idp|u", "u@example.com", "U", setOf("8f1c-guid"))
                assertTrue(directory.teams().isEmpty())
                val team = asCaller(admin) { organization.createTeam("SRE", "sre", null) }
                asCaller(admin) { organization.linkGroups(team.id, TeamGroups(setOf("8f1c-guid"), emptySet())) }
                assertEquals(TeamRole.MEMBER, users.byEmail("u@example.com")!!.teams[team.id])
                asCaller(admin) { organization.linkGroups(team.id, TeamGroups(emptySet(), emptySet())) }
                assertEquals(
                    TeamRole.MEMBER,
                    users.byEmail("u@example.com")!!.teams[team.id],
                    "unlinking keeps the members as manual members",
                )
            }

        @Test
        fun `manual changes to members or owners that groups manage are a conflict`() =
            suspendTest {
                val admin = identity.principalForUser(identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
                val u = identity.upsertSso("idp|u", "u@example.com", "U", setOf("members"))
                val v = identity.upsertSso("idp|v", "v@example.com", "V")
                val team = asCaller(admin) { organization.createTeam("SRE", "sre", null) }
                asCaller(admin) { organization.linkGroups(team.id, TeamGroups(setOf("members"), emptySet())) }
                assertFailsWith<Conflict> { asCaller(admin) { identity.setTeamMember(team.id, v.id, TeamRole.MEMBER) } }
                assertFailsWith<Conflict> { asCaller(admin) { identity.setTeamMember(team.id, u.id, null) } }
                asCaller(admin) { identity.setTeamMember(team.id, u.id, TeamRole.ADMIN) }
                asCaller(admin) { organization.linkGroups(team.id, TeamGroups(setOf("members"), setOf("owners"))) }
                assertEquals(TeamRole.MEMBER, users.get(u.id)!!.teams[team.id])
                assertFailsWith<Conflict> { asCaller(admin) { identity.setTeamMember(team.id, u.id, TeamRole.ADMIN) } }
                assertFailsWith<Conflict> { asCaller(admin) { identity.updateUser(v.id, teamsUpdate = mapOf(team.id to TeamRole.MEMBER)) } }
            }

        private suspend fun OrganizationAdmin.linkGroups(
            teamId: UUID,
            groups: TeamGroups,
        ) = updateTeam(teamId, null, null, null, keepProject = true, groups = groups)
    }
