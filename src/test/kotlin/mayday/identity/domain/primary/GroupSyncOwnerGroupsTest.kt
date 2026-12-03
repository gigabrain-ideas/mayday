package mayday.identity.domain.primary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import mayday.ComponentTest
import mayday.directory.domain.primary.Directory
import mayday.identity.domain.primary.Identity
import mayday.identity.domain.model.TeamRole
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource

/** Sign-in groups create teams. Groups with the owner suffix make team administrators. */
@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.admin-emails=admin@example.com",
        "mayday.groups.auto-create=true",
        "mayday.groups.filter=^oncall-",
        "mayday.groups.owner-suffix=-owners",
    ],
)
class GroupSyncOwnerGroupsTest {
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var directory: Directory

    @Test
    fun `sign-in groups create teams and keep the membership equal to the groups`() = suspendTest {
        val ana = identity.upsertSso("idp|ana", "ana@example.com", "Ana", setOf("oncall-payments", "oncall-payments-owners", "staff"))
        val team = directory.teams().single()
        assertEquals("oncall-payments", team.name)
        assertEquals(setOf("oncall-payments"), team.memberGroups)
        assertEquals(setOf("oncall-payments-owners"), team.ownerGroups)
        assertEquals(TeamRole.ADMIN, ana.teams[team.id])

        val ben = identity.upsertSso("idp|ben", "ben@example.com", "Ben", setOf("oncall-payments"))
        assertEquals(TeamRole.MEMBER, ben.teams[team.id])

        val anaAgain = identity.upsertSso("idp|ana", "ana@example.com", "Ana", setOf("oncall-payments"))
        assertEquals(TeamRole.MEMBER, anaAgain.teams[team.id])
        val anaGone = identity.upsertSso("idp|ana", "ana@example.com", "Ana", emptySet())
        assertNull(anaGone.teams[team.id])
    }
}
