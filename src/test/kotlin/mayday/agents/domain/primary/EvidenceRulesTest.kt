package mayday.agents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.services.Prompts
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertTrue

/** The built-in agent names a cause only with evidence. Without evidence it tells which instrumentation is necessary to find the cause. */
@ComponentTest
class EvidenceRulesTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val incidents: Incidents,
    ) {
        private suspend fun requestFor(action: AgentAction): LlmRequest {
            f.enableLlm()
            val i =
                asCaller(
                    f.member,
                ) { incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
            val before = f.llm.requests.size
            f.llm.answer("done")
            asCaller(f.member) { invocation.invoke(action, SubjectKind.INCIDENT, i.key, null, "") }
            eventually { f.llm.requests.size > before }
            return f.llm.requests.last()
        }

        @Test
        fun `the system prompt forbids a root cause without evidence and asks for instrumentation guidance`() =
            suspendTest {
                val system = requestFor(AgentAction.ANALYZE).system.lowercase()
                assertTrue("root cause" in system && "evidence" in system, "the system prompt has no rule about root causes and evidence")
                assertTrue("instrumentation" in system, "the system prompt does not ask for instrumentation guidance")
            }

        @Test
        fun `cause-related tasks tell the agent what to do when evidence is missing`() =
            suspendTest {
                for (action in listOf(AgentAction.ANALYZE, AgentAction.PATCH, AgentAction.POSTMORTEM)) {
                    val system = requestFor(action).system
                    assertTrue(Prompts.guidance(action) in system, "the $action guidance is not in the system prompt")
                    assertTrue(
                        "instrumentation" in Prompts.guidance(action),
                        "the $action guidance does not say what to do without evidence",
                    )
                }
            }
    }
