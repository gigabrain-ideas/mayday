package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.primary.Agents
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamLead
import mayday.organization.domain.model.TeamRole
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
                    asCaller(f.viewer) { identity.teamMembers("checkout") }.single { it.actor.id == f.viewerUser.id }.role,
                )
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, TeamRole.ADMIN) }
                assertFailsWith<Forbidden> { asCaller(f.lead) { identity.setTeamMember(f.other.id, f.viewerUser.id, TeamRole.MEMBER) } }
                assertFailsWith<Forbidden> { asCaller(f.viewer) { identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.ADMIN) } }
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.viewerUser.id, null) }
                assertTrue(asCaller(f.viewer) { identity.teamMembers(f.team.id) }.none { it.actor.id == f.viewerUser.id })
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
