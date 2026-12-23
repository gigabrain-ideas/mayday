package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamGroups
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.NotFound
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.core.AuthenticationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Administrators own the projects and the teams of the organization. */
@ComponentTest
class OrganizationAdminTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val organization: OrganizationAdmin,
        private val directory: Organization,
        private val queries: OrganizationQueries,
    ) {
        @Test
        fun `an administrator creates, changes and deletes a project and its team`() =
            suspendTest {
                asCaller(f.admin) {
                    val project = organization.createProject(" Search ")
                    assertEquals("Search", directory.project(project.id).name)
                    organization.updateProject(project.id, "Search 2", null)
                    assertEquals("Search 2", directory.project(project.id).name)
                    val team = organization.createTeam("Search EU", null, project.id)
                    assertEquals("search-eu", directory.team(team.id).alertLabel)
                    organization.updateTeam(team.id, "Search US", null, null, keepProject = true)
                    assertEquals("Search US" to project.id, directory.team(team.id).let { it.name to it.projectId })
                    assertFailsWith<Conflict> { organization.deleteProject(project.id) }
                    organization.deleteTeam(team.id)
                    assertNull(directory.teamOrNull(team.id))
                    organization.deleteProject(project.id)
                    assertFailsWith<NotFound> { directory.project(project.id) }
                }
            }

        @Test
        fun `a team lead, an administrator with a token that has no admin scope and a call with no caller change no project and no team`() =
            suspendTest {
                val changes: List<suspend () -> Any> =
                    listOf(
                        { organization.createProject("Mine") },
                        { organization.updateProject(f.project.id, "Mine", null) },
                        { organization.deleteProject(f.project.id) },
                        { organization.createTeam("Mine", null, null) },
                        { organization.updateTeam(f.team.id, "Mine", null, null, groups = TeamGroups(setOf("mine"))) },
                        { organization.deleteTeam(f.other.id) },
                    )
                val noAdminScope = f.identity.principalForUser(f.adminUser, setOf(TokenScope.READ, TokenScope.WRITE))
                for (change in changes) {
                    assertFailsWith<Forbidden> { asCaller(f.lead) { change() } }
                    assertFailsWith<Forbidden> { asCaller(noAdminScope) { change() } }
                    assertFailsWith<AuthenticationException> { change() }
                }
                assertEquals(listOf(f.project), asCaller(f.viewer) { queries.projects() })
                assertEquals(setOf(f.team, f.other), directory.teams().toSet())
            }

        @Test
        fun `an administrator creates a team with an identity provider group and the people of the group become members at once`() =
            suspendTest {
                val ana = f.identity.upsertSso("idp|ana", "ana@example.com", "Ana", setOf("search-people"))
                assertTrue(ana.teams.isEmpty())
                val team =
                    asCaller(f.admin) { organization.createTeam("Search", null, null, groups = TeamGroups(setOf(" search-people "))) }
                assertEquals(setOf("search-people"), team.memberGroups)
                assertEquals(
                    setOf(team.id),
                    f.users
                        .get(ana.id)!!
                        .teams.keys,
                )
            }

        @Test
        fun `a viewer lists the projects and the teams and an integration that only sends alerts does not`() =
            suspendTest {
                assertEquals(listOf(f.project), asCaller(f.viewer) { queries.projects() })
                assertEquals(listOf(f.team, f.other), asCaller(f.viewer) { queries.teams() })
                val grafana = Principal.integration("grafana")
                assertFailsWith<Forbidden> { asCaller(grafana) { queries.projects() } }
                assertFailsWith<Forbidden> { asCaller(grafana) { queries.teams() } }
            }
    }
