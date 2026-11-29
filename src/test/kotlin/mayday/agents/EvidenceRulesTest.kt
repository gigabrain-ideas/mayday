package mayday.agents

import kotlin.test.Test
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.incidents.ports.primary.Incidents
import mayday.agents.domain.model.AgentAction
import mayday.agents.ports.primary.AgentRuns
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.SubjectKind

/** The built-in agent names a cause only with evidence. Without evidence it tells which instrumentation is necessary to find the cause. */
@ComponentTest
class EvidenceRulesTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var agentRuns: AgentRuns
    @Autowired private lateinit var incidents: Incidents

    private suspend fun requestFor(action: AgentAction): LlmRequest {
        f.enableLlm()
        val i = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        val before = f.llm.requests.size
        f.llm.answer("done")
        agentRuns.trigger(f.member, action, SubjectKind.INCIDENT, i.key, null, "")
        eventually { f.llm.requests.size > before }
        return f.llm.requests.last()
    }

    private fun LlmRequest.task() = messages.first().blocks.filterIsInstance<LlmBlock.Text>().first { "Task:" in it.text }.text.lowercase()

    @Test
    fun `the system prompt forbids a root cause without evidence and asks for instrumentation guidance`() = suspendTest {
        val system = requestFor(AgentAction.ANALYZE).system.lowercase()
        assertTrue("root cause" in system && "evidence" in system, "the system prompt has no rule about root causes and evidence")
        assertTrue("instrumentation" in system, "the system prompt does not ask for instrumentation guidance")
    }

    @Test
    fun `cause-related tasks tell the agent what to do when evidence is missing`() = suspendTest {
        for (action in listOf(AgentAction.ANALYZE, AgentAction.PATCH, AgentAction.POSTMORTEM)) {
            val task = requestFor(action).task()
            assertTrue("instrumentation" in task, "the $action task does not say what to do without evidence: $task")
        }
    }
}
