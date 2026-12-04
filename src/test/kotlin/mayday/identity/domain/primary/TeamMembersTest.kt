package mayday.identity.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.primary.Identity
import mayday.identity.domain.services.asCaller
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@ComponentTest
class TeamMembersTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var identity: Identity

    @Test
    fun `team owners add, promote and remove members of their team only`() = suspendTest {
        asCaller(f.lead) { identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.MEMBER) }
        assertEquals(TeamRole.MEMBER, asCaller(f.viewer) { identity.teamMembers("checkout") }.single { it.userId == f.viewerUser.id }.role)
        asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, TeamRole.ADMIN) }
        assertFailsWith<Forbidden> { asCaller(f.lead) { identity.setTeamMember(f.other.id, f.viewerUser.id, TeamRole.MEMBER) } }
        assertFailsWith<Forbidden> { asCaller(f.viewer) { identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.ADMIN) } }
        asCaller(f.lead) { identity.setTeamMember(f.team.id, f.viewerUser.id, null) }
        assertTrue(asCaller(f.viewer) { identity.teamMembers(f.team.id) }.none { it.userId == f.viewerUser.id })
    }
}
