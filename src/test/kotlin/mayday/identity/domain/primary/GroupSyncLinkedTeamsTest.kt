package mayday.identity.domain.primary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.directory.domain.primary.Directory
import mayday.identity.domain.primary.Identity
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.secondary.UserRepository
import mayday.shared.domain.model.Conflict
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import mayday.identity.domain.primary.Provisioning

/** Without auto-create, only teams that an administrator linked follow the sign-in groups. */
@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.admin-emails=admin@example.com",
    ],
)
class GroupSyncLinkedTeamsTest {
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var directory: Directory
    @Autowired private lateinit var provisioning: Provisioning
    @Autowired private lateinit var users: UserRepository

    @Test
    fun `without auto-create only teams that an administrator linked follow the groups`() = suspendTest {
        val admin = identity.principalForUser(identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
        identity.upsertSso("idp|u", "u@example.com", "U", setOf("8f1c-guid"))
        assertTrue(directory.teams().isEmpty())
        val team = directory.createTeam("SRE", "sre", null)
        provisioning.linkTeam(admin, team.id, setOf("8f1c-guid"), emptySet())
        assertEquals(TeamRole.MEMBER, users.byEmail("u@example.com")!!.teams[team.id])
        provisioning.linkTeam(admin, team.id, emptySet(), emptySet())
        assertEquals(TeamRole.MEMBER, users.byEmail("u@example.com")!!.teams[team.id], "unlinking keeps the members as manual members")
    }

    @Test
    fun `manual changes to members or owners that groups manage are a conflict`() = suspendTest {
        val admin = identity.principalForUser(identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
        val u = identity.upsertSso("idp|u", "u@example.com", "U", setOf("members"))
        val v = identity.upsertSso("idp|v", "v@example.com", "V")
        val team = directory.createTeam("SRE", "sre", null)
        provisioning.linkTeam(admin, team.id, setOf("members"), emptySet())
        assertFailsWith<Conflict> { identity.setTeamMember(admin, team.id, v.id, TeamRole.MEMBER) }
        assertFailsWith<Conflict> { identity.setTeamMember(admin, team.id, u.id, null) }
        identity.setTeamMember(admin, team.id, u.id, TeamRole.ADMIN)
        provisioning.linkTeam(admin, team.id, setOf("members"), setOf("owners"))
        assertEquals(TeamRole.MEMBER, users.get(u.id)!!.teams[team.id])
        assertFailsWith<Conflict> { identity.setTeamMember(admin, team.id, u.id, TeamRole.ADMIN) }
        assertFailsWith<Conflict> { identity.updateUser(admin, v.id, teamsUpdate = mapOf(team.id to TeamRole.MEMBER)) }
    }
}
