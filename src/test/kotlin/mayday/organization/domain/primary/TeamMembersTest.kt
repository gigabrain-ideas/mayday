package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.primary.Agents
import mayday.organization.domain.model.CallerPermissions
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamLead
import mayday.organization.domain.model.TeamPermissions
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Forbidden
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class TeamMembersTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val identity: Identity,
        private val agents: Agents,
    ) {
        @Test
        fun `the team lead adds, promotes and removes members of the team only`() =
            suspendTest {
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.MEMBER) }
                assertEquals(
                    TeamRole.MEMBER,
                    asCaller(f.viewer) { identity.teamMembers(f.team.id) }.single { it.actor.id == f.viewerUser.id }.role,
                )
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, TeamRole.ADMIN) }
                assertFailsWith<Forbidden> { asCaller(f.lead) { identity.setTeamMember(f.other.id, f.viewerUser.id, TeamRole.MEMBER) } }
                assertFailsWith<Forbidden> { asCaller(f.viewer) { identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.ADMIN) } }
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.viewerUser.id, null) }
                assertTrue(asCaller(f.viewer) { identity.teamMembers(f.team.id) }.none { it.actor.id == f.viewerUser.id })
            }

        @Test
        fun `a person learns what they may do from their role and from their token`() =
            suspendTest {
                assertEquals(CallerPermissions(write = true, administer = true), asCaller(f.admin) { identity.permissions() })
                assertEquals(CallerPermissions(write = true, administer = false), asCaller(f.member) { identity.permissions() })
                assertEquals(CallerPermissions(write = false, administer = false), asCaller(f.viewer) { identity.permissions() })
                val readOnly = identity.principalForUser(f.adminUser, setOf(TokenScope.READ))
                assertEquals(CallerPermissions(write = false, administer = false), asCaller(readOnly) { identity.permissions() })
            }

        @Test
        fun `a team lead manages the members and the on-call of their team only`() =
            suspendTest {
                val all = TeamPermissions(manageMembers = true, manageOnCall = true)
                val nothing = TeamPermissions(manageMembers = false, manageOnCall = false)
                assertEquals(all, asCaller(f.lead) { identity.permissions(f.team) })
                assertEquals(nothing, asCaller(f.lead) { identity.permissions(f.other) })
                assertEquals(nothing, asCaller(f.member) { identity.permissions(f.team) })
                val projectAdmin = f.signedIn(f.memberUser.copy(projectAdmin = setOf(f.project.id)))
                assertEquals(all, asCaller(projectAdmin) { identity.permissions(f.team) })
                assertEquals(nothing, asCaller(projectAdmin) { identity.permissions(f.other) })
            }

        @Test
        fun `an agent is a team member, and as team lead it manages the team`() =
            suspendTest {
                val agent =
                    asCaller(f.admin) {
                        agents.create(
                            AgentInput(
                                "Ops bot",
                                delivery = Delivery.PULL,
                                actions = setOf(AgentAction.ANALYZE),
                                role = OrgRole.MEMBER,
                                clientId = "ops-bot",
                            ),
                        )
                    }.agent
                val added = asCaller(f.lead) { identity.setTeamMember(f.team.id, agent.id, TeamRole.ADMIN) }
                assertIs<TeamLead>(added)
                assertTrue(added.manages)
                val listed = asCaller(f.viewer) { identity.teamMembers(f.team.id) }.single { it.actor.id == agent.id }
                assertTrue(listed.isAgent)
                val bot = identity.agentSignIn(asCaller(f.admin) { agents.get(agent.id) })
                asCaller(bot) { identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.MEMBER) }
                assertFailsWith<Forbidden> { asCaller(bot) { identity.setTeamMember(f.other.id, f.viewerUser.id, TeamRole.MEMBER) } }
                assertNull(asCaller(f.lead) { identity.setTeamMember(f.team.id, agent.id, null) })
                assertTrue(asCaller(f.viewer) { identity.teamMembers(f.team.id) }.none { it.actor.id == agent.id })
            }
    }
