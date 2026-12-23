package mayday.agents.domain.primary

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.primary.AlertQueries
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** An administrator decides for which teams external agents may write (`mcp.write_enabled`). Here: the Checkout team, and not the SRE team. */
@ComponentTest
class McpWriteSwitchTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val tools: ToolCatalog,
        private val incidents: Incidents,
        private val incidentQueries: IncidentQueries,
        private val alertQueries: AlertQueries,
    ) {
        private suspend fun writesOnlyForCheckout() =
            asCaller(f.admin) { f.policy.set(Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", Enforcement.NONE) }

        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
            }

        private suspend fun setTeams(
            ref: String,
            vararg teams: UUID,
            internal: Boolean = false,
        ) = tools.call(
            f.member,
            "update_incident",
            buildJsonObject {
                put("ref", ref)
                putJsonArray("teams") { teams.forEach { add(it.toString()) } }
            },
            internal,
        )

        private suspend fun setTeamSetting(team: UUID) =
            tools.call(
                f.admin,
                "set_setting",
                buildJsonObject {
                    put("scope", "TEAM")
                    put("scope_id", team.toString())
                    put("key", Keys.POSTMORTEM_DUE_DAYS)
                    put("value", "3")
                },
                internal = false,
            )

        private suspend fun dueDays(team: UUID) = f.policy.effective(listOf(team))[Keys.POSTMORTEM_DUE_DAYS]

        @Test
        fun `an external agent adds a team that did not turn on MCP writes to an incident and is refused, and the team gets no alert`() =
            suspendTest {
                writesOnlyForCheckout()
                val i = incident()

                assertEquals("forbidden", setTeams(i.key, f.team.id, f.other.id).code)

                assertEquals(listOf(f.team.id), asCaller(f.member) { incidentQueries.get(i.id) }.teamIds)
                val alerted = asCaller(f.admin) { alertQueries.list(AlertFilter(), null, 100) }.items.flatMap { it.teamIds }
                assertEquals(listOf(f.team.id), alerted)
            }

        @Test
        fun `an external agent adds a team that turned on MCP writes to an incident`() =
            suspendTest {
                writesOnlyForCheckout()
                asCaller(f.admin) { f.policy.set(Scope.TEAM, f.other.id, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                val i = incident()

                val out = setTeams(i.key, f.team.id, f.other.id)

                assertFalse(out.isError, out.content)
                assertEquals(listOf(f.team.id, f.other.id), asCaller(f.member) { incidentQueries.get(i.id) }.teamIds)
            }

        @Test
        fun `the built-in agent adds a team to an incident while MCP writes are off`() =
            suspendTest {
                val i = incident()

                val out = setTeams(i.key, f.team.id, f.other.id, internal = true)

                assertFalse(out.isError, out.content)
                assertEquals(listOf(f.team.id, f.other.id), asCaller(f.member) { incidentQueries.get(i.id) }.teamIds)
            }

        @Test
        fun `an administrator changes a team setting over MCP only when that team turned on MCP writes`() =
            suspendTest {
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                asCaller(f.admin) { f.policy.set(Scope.TEAM, f.other.id, Keys.MCP_WRITE, "false", Enforcement.NONE) }
                val before = dueDays(f.other.id)

                assertEquals("forbidden", setTeamSetting(f.other.id).code)
                assertEquals(before, dueDays(f.other.id))

                val out = setTeamSetting(f.team.id)
                assertFalse(out.isError, out.content)
                assertEquals("3", dueDays(f.team.id))
            }
    }
