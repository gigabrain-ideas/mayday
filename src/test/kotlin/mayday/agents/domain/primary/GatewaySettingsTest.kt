package mayday.agents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.LlmView
import mayday.agents.domain.model.McpServerInput
import mayday.agents.domain.model.OAuthGrant
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.LlmSettings
import mayday.agents.domain.primary.McpServers
import mayday.agents.infrastructure.ratelimit.DEFAULT_COOLDOWN
import mayday.agents.infrastructure.ratelimit.parseRetryAfter
import mayday.agents.infrastructure.ratelimit.statedCooldown
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.infrastructure.credentials.GatewayAuth
import mayday.shared.infrastructure.credentials.GatewayIdentity
import mayday.shared.infrastructure.credentials.StaticCredential
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.toJson
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class GatewaySettingsTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val llmSettings: LlmSettings,
        private val gatewayIdentity: GatewayIdentity,
        private val mcpServers: McpServers,
        private val incidents: Incidents,
        private val alerts: Alerts,
    ) {
        @Test
        fun `identity headers carry the token in the configured style plus the custom headers`() =
            suspendTest {
                val bearer =
                    GatewayAuth(
                        AuthStyle.BEARER,
                        StaticCredential("t1"),
                        mapOf(
                            "x-company-agent-id" to "agent-42",
                            "x-team" to "sre",
                        ),
                    )
                assertEquals(mapOf("x-company-agent-id" to "agent-42", "x-team" to "sre", "Authorization" to "Bearer t1"), bearer.headers())
                val spoof = GatewayAuth(AuthStyle.BEARER, StaticCredential("t1"), mapOf("Authorization" to "Bearer fixed"))
                assertEquals("Bearer t1", spoof.headers()["Authorization"], "the token wins over a custom header of the same name")
                val apiKey = GatewayAuth(AuthStyle.API_KEY, StaticCredential("t2"))
                assertEquals(mapOf("x-api-key" to "t2"), apiKey.headers())
                assertEquals(emptyMap(), GatewayAuth(AuthStyle.BEARER, null).headers())
            }

        @Test
        fun `the provider decides the default auth style`() =
            suspendTest {
                asCaller(f.admin) {
                    llmSettings.updateLlm(
                        LlmInput(
                            provider = "openai",
                            apiKey = "k",
                            enabled = true,
                            headers =
                                mapOf("x-company-agent-id" to "a-1"),
                        ),
                    )
                }
                agents.internalReady().let(::assertTrue)
                val auth = gatewayIdentity.gatewayAuth()
                assertEquals(mapOf("x-company-agent-id" to "a-1", "Authorization" to "Bearer k"), auth.headers())
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(provider = "anthropic")) }
                assertEquals("k", gatewayIdentity.gatewayAuth().headers()["x-api-key"])
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(authStyle = AuthStyle.BEARER)) }
                assertEquals("Bearer k", gatewayIdentity.gatewayAuth().headers()["Authorization"])
            }

        @Test
        fun `an admin saves the default auth style and it still follows a later change of the provider`() =
            suspendTest {
                val anthropic = asCaller(f.admin) { llmSettings.updateLlm(LlmInput(provider = "anthropic", authStyle = AuthStyle.API_KEY)) }
                assertEquals(mapOf("anthropic" to AuthStyle.API_KEY, "openai" to AuthStyle.BEARER), anthropic.defaultAuthStyles)
                assertEquals(AuthStyle.BEARER, asCaller(f.admin) { llmSettings.updateLlm(LlmInput(provider = "openai")) }.authStyle)
                val own = asCaller(f.admin) { llmSettings.updateLlm(LlmInput(authStyle = AuthStyle.API_KEY)) }
                assertEquals(AuthStyle.API_KEY, own.authStyle, "a style that differs from the default stays")
            }

        @Test
        fun `invalid settings are rejected`() =
            suspendTest {
                assertFailsWith<Invalid> { asCaller(f.admin) { llmSettings.updateLlm(LlmInput(provider = "gemini")) } }
                assertFailsWith<Invalid> { asCaller(f.admin) { llmSettings.updateLlm(LlmInput(baseUrl = "ftp://gateway")) } }
                assertFailsWith<Invalid> { asCaller(f.admin) { llmSettings.updateLlm(LlmInput(headers = mapOf("x:y" to "1"))) } }
                assertFailsWith<Forbidden> { asCaller(f.member) { llmSettings.updateLlm(LlmInput(enabled = true)) } }
            }

        @Test
        fun `readiness follows the credential source`() =
            suspendTest {
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(enabled = true, credential = CredentialMode.OAUTH2)) }
                assertFalse(agents.internalReady(), "OAuth 2.0 needs a token URL, a client ID and a secret or assertion")
                asCaller(f.admin) {
                    llmSettings.updateLlm(
                        LlmInput(tokenUrl = "https://idp.example.com/oauth2/token", clientId = "c", assertionFile = "/var/run/token"),
                    )
                }
                assertTrue(agents.internalReady())
                asCaller(f.admin) {
                    llmSettings.updateLlm(
                        LlmInput(tokenUrl = "", issuer = "https://idp.example.com", clientId = "", grant = OAuthGrant.TOKEN_EXCHANGE),
                    )
                }
                assertTrue(agents.internalReady(), "token exchange with issuer discovery needs only the subject token file")
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(grant = OAuthGrant.CLIENT_CREDENTIALS)) }
                assertFalse(agents.internalReady(), "client credentials need a client ID")
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(credential = CredentialMode.FILE)) }
                assertFalse(agents.internalReady())
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(tokenFile = "/var/run/gateway/token")) }
                assertTrue(agents.internalReady())
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(credential = CredentialMode.NONE)) }
                assertTrue(agents.internalReady())
            }

        @Test
        fun `secrets never appear in the view`() =
            suspendTest {
                val v = asCaller(f.admin) { llmSettings.updateLlm(LlmInput(apiKey = "sk-secret", clientSecret = "cs-secret")) }
                assertTrue(v.hasApiKey && v.hasClientSecret)
                assertFalse(JSON.encodeToString(v.toJson()).contains("secret\""))
                assertFalse(JSON.encodeToString(v.toJson()).let { it.contains("sk-secret") || it.contains("cs-secret") })
            }

        @Test
        fun `MCP servers store the identity mode`() =
            suspendTest {
                val s =
                    asCaller(f.admin) {
                        mcpServers.saveMcpServer(
                            null,
                            McpServerInput("Tools gateway", "https://tools.example.com/mcp", useAgentIdentity = true),
                        )
                    }
                assertTrue(s.useAgentIdentity)
                assertTrue(asCaller(f.viewer) { mcpServers.mcpServers() }.single().useAgentIdentity)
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

            fun of(
                vararg h: Pair<String, String>,
                body: String? = null,
            ): Duration? {
                val map = h.toMap()
                return statedCooldown({ n -> map.entries.filter { it.key.equals(n, true) }.map { it.value } }, body, now)
            }
            assertEquals(Duration.ofSeconds(30), of("retry-after" to "30", "retry-after-ms" to "1000"))
            assertEquals(Duration.ofSeconds(1), of("Retry-After-Ms" to "1000", "RateLimit-Reset" to "50"))
            assertEquals(Duration.ofSeconds(45), of("RateLimit" to "\"default\";r=0;t=45", "RateLimit-Reset" to "50"))
            assertEquals(Duration.ofSeconds(50), of("RateLimit-Reset" to "50"))
            assertEquals(Duration.ofSeconds(20), of("X-RateLimit-Reset" to "20"))
            assertEquals(Duration.ofMinutes(5), of("X-RateLimit-Reset" to now.plusSeconds(300).epochSecond.toString()))
            assertEquals(
                Duration.ofMinutes(2),
                of(
                    "anthropic-ratelimit-tokens-reset" to "2026-11-20T10:02:00Z",
                    "anthropic-ratelimit-requests-reset" to "2026-11-20T10:00:10Z",
                ),
            )
            assertEquals(Duration.ofMillis(1_500), of("x-ratelimit-reset-requests" to "1.5s"))
            assertEquals(Duration.ofMillis(250), of("x-ratelimit-reset-tokens" to "250ms"))
            assertEquals(Duration.ofSeconds(12), of(body = """{"retry_after": 12}"""))
            assertNull(of(body = """{"error":{"message":"try again in 30 seconds"}}"""))
            assertNull(of("Retry-After" to "soon"))
            assertNull(of())
            assertEquals(Duration.ofMinutes(15), DEFAULT_COOLDOWN)
        }
    }
