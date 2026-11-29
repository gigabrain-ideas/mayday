package mayday.agents

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.model.Invalid
import mayday.suspendTest

@ComponentTest
class GatewaySettingsTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @Test
    fun `identity headers carry the token in the configured style plus the custom headers`() = suspendTest {
        val bearer = GatewayAuth(AuthStyle.BEARER, StaticCredential("t1"), mapOf("x-company-agent-id" to "agent-42", "x-team" to "sre"))
        assertEquals(mapOf("x-company-agent-id" to "agent-42", "x-team" to "sre", "Authorization" to "Bearer t1"), bearer.headers())
        val spoof = GatewayAuth(AuthStyle.BEARER, StaticCredential("t1"), mapOf("Authorization" to "Bearer fixed"))
        assertEquals("Bearer t1", spoof.headers()["Authorization"], "the token wins over a custom header of the same name")
        val apiKey = GatewayAuth(AuthStyle.API_KEY, StaticCredential("t2"))
        assertEquals(mapOf("x-api-key" to "t2"), apiKey.headers())
        assertEquals(emptyMap(), GatewayAuth.none.headers())
    }

    @Test
    fun `the provider decides the default auth style`() = suspendTest {
        agents.updateLlm(f.admin, LlmInput(provider = "openai", apiKey = "k", enabled = true, headers = mapOf("x-company-agent-id" to "a-1")))
        agents.internalReady().let(::assertTrue)
        val auth = agents.gatewayAuth()
        assertEquals(mapOf("x-company-agent-id" to "a-1", "Authorization" to "Bearer k"), auth.headers())
        agents.updateLlm(f.admin, LlmInput(provider = "anthropic"))
        assertEquals("k", agents.gatewayAuth().headers()["x-api-key"])
        agents.updateLlm(f.admin, LlmInput(authStyle = AuthStyle.BEARER))
        assertEquals("Bearer k", agents.gatewayAuth().headers()["Authorization"])
    }

    @Test
    fun `invalid settings are rejected`() = suspendTest {
        assertFailsWith<Invalid> { agents.updateLlm(f.admin, LlmInput(provider = "gemini")) }
        assertFailsWith<Invalid> { agents.updateLlm(f.admin, LlmInput(baseUrl = "ftp://gateway")) }
        assertFailsWith<Invalid> { agents.updateLlm(f.admin, LlmInput(headers = mapOf("x:y" to "1"))) }
        assertFailsWith<mayday.shared.domain.model.Forbidden> { agents.updateLlm(f.member, LlmInput(enabled = true)) }
    }

    @Test
    fun `readiness follows the credential source`() = suspendTest {
        agents.updateLlm(f.admin, LlmInput(enabled = true, credential = CredentialMode.OAUTH2))
        assertFalse(agents.internalReady(), "OAuth 2.0 needs a token URL, a client ID and a secret or assertion")
        agents.updateLlm(f.admin, LlmInput(tokenUrl = "https://idp.example.com/oauth2/token", clientId = "c", assertionFile = "/var/run/token"))
        assertTrue(agents.internalReady())
        agents.updateLlm(f.admin, LlmInput(tokenUrl = "", issuer = "https://idp.example.com", clientId = "", grant = OAuthGrant.TOKEN_EXCHANGE))
        assertTrue(agents.internalReady(), "token exchange with issuer discovery needs only the subject token file")
        agents.updateLlm(f.admin, LlmInput(grant = OAuthGrant.CLIENT_CREDENTIALS))
        assertFalse(agents.internalReady(), "client credentials need a client ID")
        agents.updateLlm(f.admin, LlmInput(credential = CredentialMode.FILE))
        assertFalse(agents.internalReady())
        agents.updateLlm(f.admin, LlmInput(tokenFile = "/var/run/gateway/token"))
        assertTrue(agents.internalReady())
        agents.updateLlm(f.admin, LlmInput(credential = CredentialMode.NONE))
        assertTrue(agents.internalReady())
    }

    @Test
    fun `secrets never appear in the view`() = suspendTest {
        val v = agents.updateLlm(f.admin, LlmInput(apiKey = "sk-secret", clientSecret = "cs-secret"))
        assertTrue(v.hasApiKey && v.hasClientSecret)
        assertFalse(mayday.shared.domain.model.JSON.encodeToString(mayday.agents.LlmView.serializer(), v).contains("secret\""))
        assertFalse(mayday.shared.domain.model.JSON.encodeToString(mayday.agents.LlmView.serializer(), v).let { it.contains("sk-secret") || it.contains("cs-secret") })
    }

    @Test
    fun `MCP servers store the identity mode`() = suspendTest {
        val s = agents.saveMcpServer(f.admin, null, mayday.agents.McpServerInput("Tools gateway", "https://tools.example.com/mcp", useAgentIdentity = true))
        assertTrue(s.useAgentIdentity)
        assertTrue(agents.mcpServers(f.viewer).single().useAgentIdentity)
    }

    @Test
    fun `Retry-After accepts seconds and HTTP dates`() {
        assertEquals(Duration.ofSeconds(120), parseRetryAfter("120"))
        val now = Instant.parse("2026-11-20T10:00:00Z")
        assertEquals(Duration.ofSeconds(90), parseRetryAfter("Fri, 20 Nov 2026 10:01:30 GMT", now))
        assertNull(parseRetryAfter(""))
        assertNull(parseRetryAfter("soon"))
    }

    @Test
    fun `the stated cooldown comes from headers by precedence, then the JSON body, never from message text`() {
        val now = Instant.parse("2026-11-20T10:00:00Z")
        fun of(vararg h: Pair<String, String>, body: String? = null): Duration? {
            val map = h.toMap()
            return statedCooldown({ n -> map.entries.filter { it.key.equals(n, true) }.map { it.value } }, body, now)
        }
        assertEquals(Duration.ofSeconds(30), of("retry-after" to "30", "retry-after-ms" to "1000"))
        assertEquals(Duration.ofSeconds(1), of("Retry-After-Ms" to "1000", "RateLimit-Reset" to "50"))
        assertEquals(Duration.ofSeconds(45), of("RateLimit" to "\"default\";r=0;t=45", "RateLimit-Reset" to "50"))
        assertEquals(Duration.ofSeconds(50), of("RateLimit-Reset" to "50"))
        assertEquals(Duration.ofSeconds(20), of("X-RateLimit-Reset" to "20"))
        assertEquals(Duration.ofMinutes(5), of("X-RateLimit-Reset" to now.plusSeconds(300).epochSecond.toString()))
        assertEquals(Duration.ofMinutes(2), of("anthropic-ratelimit-tokens-reset" to "2026-11-20T10:02:00Z", "anthropic-ratelimit-requests-reset" to "2026-11-20T10:00:10Z"))
        assertEquals(Duration.ofMillis(1_500), of("x-ratelimit-reset-requests" to "1.5s"))
        assertEquals(Duration.ofMillis(250), of("x-ratelimit-reset-tokens" to "250ms"))
        assertEquals(Duration.ofSeconds(12), of(body = """{"retry_after": 12}"""))
        assertNull(of(body = """{"error":{"message":"try again in 30 seconds"}}"""))
        assertNull(of("Retry-After" to "soon"))
        assertNull(of())
        assertEquals(Duration.ofMinutes(15), DEFAULT_COOLDOWN)
    }
}
