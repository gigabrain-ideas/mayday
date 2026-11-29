package mayday.agents

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary

@TestConfiguration(proxyBeanMethods = false)
class GatewayEnvironmentConfig {
    @Bean @Primary
    fun gatewayEnvironment() = LlmEnvironment(
        provider = "openai", baseUrl = "https://ai-gateway.example.com/openai/v1", enabled = true,
        credential = CredentialMode.OAUTH2, tokenUrl = "https://idp.example.com/oauth2/token",
        clientId = "client", assertionFile = "/var/run/secrets/mayday/workload-identity/token",
        scope = "ai-gateway.invoke", headers = mapOf("x-company-agent-id" to "agent-7"),
    )
}

@ComponentTest
@Import(GatewayEnvironmentConfig::class)
class LlmEnvironmentTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService

    @Test
    fun `environment settings override stored settings and lock them`() = suspendTest {
        val v = agents.llm(f.viewer)
        assertEquals("https://ai-gateway.example.com/openai/v1", v.baseUrl)
        assertEquals(AuthStyle.BEARER, v.authStyle)
        assertTrue(v.ready)
        assertTrue(v.managedFields.containsAll(listOf("provider", "baseUrl", "credential", "headers")))
        val e = assertFailsWith<Invalid> { agents.updateLlm(f.admin, LlmInput(baseUrl = "https://other.example.com")) }
        assertTrue(e.message!!.contains("environment"))
        agents.updateLlm(f.admin, LlmInput(model = "claude-opus-5-5"))
        assertEquals("claude-opus-5-5", agents.llm(f.viewer).model)
        assertTrue(agents.internalReady())
        assertEquals(INTERNAL_AGENT_ID, agents.eligible(AgentAction.ANALYZE).first().id)
    }
}
