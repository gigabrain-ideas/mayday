package mayday.shared.application.mcp

import kotlinx.serialization.json.jsonObject
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.primary.ToolCalls
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.JSON
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** An agent sends wrong arguments: the answer is `invalid` with the name of the argument, and nothing changes. */
@ComponentTest
class MaydayToolsContractTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val tools: ToolCalls,
        private val incidents: Incidents,
        private val history: History,
    ) {
        private suspend fun call(
            tool: String,
            args: String,
        ) = tools.call(f.admin, tool, JSON.parseToJsonElement(args).jsonObject, internal = true)

        private suspend fun assertInvalid(
            tool: String,
            argument: String,
            args: String,
        ) {
            val out = call(tool, args)
            assertEquals("invalid", out.code, "$tool: ${out.content}")
            assertTrue("'$argument'" in out.content, out.content)
        }

        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
            }

        @Test
        fun `an agent reports an activity with text facts, and a fact that is a list or an object is invalid`() =
            suspendTest {
                val i = incident()

                fun report(data: String) = """{"subject":"INCIDENT","id":"${i.key}","kind":"TOOL_CALL","text":"Ran a query","data":$data}"""

                assertInvalid("report_activity", "data", report("""{"x":[1]}"""))
                assertInvalid("report_activity", "data", report("""{"x":{"y":1}}"""))
                val out = call("report_activity", report("""{"exit_code":"0"}"""))
                assertFalse(out.isError, out.content)

                val reported = asCaller(f.member) { history.list(Subject.incident(i.id)) }.filter { it.text == "Ran a query" }
                assertEquals(listOf(mapOf("exit_code" to "0")), reported.map { it.data })
            }

        @Test
        fun `a list argument with a nested value is invalid`() =
            suspendTest {
                assertInvalid("get_on_call", "teams", """{"teams":[["x"]]}""")
                assertInvalid(
                    "set_postmortem",
                    "actionItems",
                    """{"ref":"${incident().key}","summary":"Pool full","actionItems":["Add an alert"]}""",
                )
                assertInvalid("draft_runbook", "labels", """{"team":"${f.team.id}","title":"t","body":"b","labels":{"service":["db"]}}""")
            }

        @Test
        fun `an administrator names the role to set, and a call without a role is invalid and changes nothing`() =
            suspendTest {
                assertInvalid("set_user_role", "role", """{"user_id":"${f.viewerUser.id}"}""")
                assertEquals(OrgRole.VIEWER, f.users.get(f.viewerUser.id)!!.orgRole)

                assertFalse(call("set_user_role", """{"user_id":"${f.viewerUser.id}","role":"MEMBER"}""").isError)
                assertEquals(OrgRole.MEMBER, f.users.get(f.viewerUser.id)!!.orgRole)
            }
    }
