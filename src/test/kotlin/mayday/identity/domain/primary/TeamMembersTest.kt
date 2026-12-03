package mayday.identity.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.primary.Identity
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
        identity.setTeamMember(f.lead, f.team.id, f.viewerUser.id, TeamRole.MEMBER)
        assertEquals(TeamRole.MEMBER, identity.teamMembers(f.viewer, "checkout").single { it.userId == f.viewerUser.id }.role)
        identity.setTeamMember(f.lead, f.team.id, f.memberUser.id, TeamRole.ADMIN)
        assertFailsWith<Forbidden> { identity.setTeamMember(f.lead, f.other.id, f.viewerUser.id, TeamRole.MEMBER) }
        assertFailsWith<Forbidden> { identity.setTeamMember(f.viewer, f.team.id, f.viewerUser.id, TeamRole.ADMIN) }
        identity.setTeamMember(f.lead, f.team.id, f.viewerUser.id, null)
        assertTrue(identity.teamMembers(f.viewer, f.team.id).none { it.userId == f.viewerUser.id })
    }
}
