package mayday.agents.domain.primary

import mayday.agents.domain.primary.Agents
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import mayday.agents.domain.model.AgentAction
import mayday.connections.domain.primary.LlmSettings
import mayday.connections.domain.model.AuthStyle
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.connections.domain.model.LlmInput

@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.llm.provider=openai",
        "mayday.llm.base-url=https://ai-gateway.example.com/openai/v1",
        "mayday.llm.enabled=true",
        "mayday.llm.credential=oauth2",
        "mayday.llm.token-url=https://idp.example.com/oauth2/token",
        "mayday.llm.client-id=client",
        "mayday.llm.assertion-file=/var/run/secrets/mayday/workload-identity/token",
        "mayday.llm.scope=ai-gateway.invoke",
        "mayday.llm.headers=x-company-agent-id=agent-7",
    ],
)
class LlmEnvironmentTest {
    @Autowired private lateinit var agents: Agents
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var llmSettings: LlmSettings

    @Test
    fun `environment settings override stored settings and lock them`() = suspendTest {
        val v = llmSettings.llm(f.viewer)
        assertEquals("https://ai-gateway.example.com/openai/v1", v.baseUrl)
        assertEquals(AuthStyle.BEARER, v.authStyle)
        assertTrue(v.ready)
        assertTrue(v.managedFields.containsAll(listOf("provider", "baseUrl", "credential", "headers")))
        val e = assertFailsWith<Invalid> { llmSettings.updateLlm(f.admin, LlmInput(baseUrl = "https://other.example.com")) }
        assertTrue(e.message!!.contains("environment"))
        llmSettings.updateLlm(f.admin, LlmInput(model = "claude-opus-5-5"))
        assertEquals("claude-opus-5-5", llmSettings.llm(f.viewer).model)
        assertTrue(agents.internalReady())
        assertEquals(INTERNAL_AGENT_ID, agents.eligible(AgentAction.ANALYZE).first().id)
    }
}
