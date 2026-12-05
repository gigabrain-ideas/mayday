package mayday.agents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.MaydayProperties
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.ClientAuth
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.OAuthGrant
import mayday.agents.domain.primary.LlmSettings
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** LLM settings that the environment sets: they win over stored values, show as managed and cannot change through UpdateLlm. */
@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.llm.provider=openai",
        "mayday.llm.model=gateway-model",
        "mayday.llm.api-key=env-secret",
        "mayday.llm.credential=static",
        "mayday.llm.headers=x-env=1",
    ],
)
class LlmSettingsContractTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val llmSettings: LlmSettings,
    ) {
        private val admin get() = f.admin

        @Test
        fun `environment values win and are listed as managed`() =
            suspendTest {
                val v = asCaller(admin) { llmSettings.llm() }
                assertEquals("openai", v.provider)
                assertEquals("gateway-model", v.model)
                assertEquals(AuthStyle.BEARER, v.authStyle, "the auth style follows the provider")
                assertTrue(v.hasApiKey)
                assertEquals(mapOf("x-env" to "1"), v.headers)
                assertEquals(setOf("provider", "model", "apiKey", "credential", "headers"), v.managedFields.toSet())
                assertTrue(!v.toString().contains("env-secret"))
            }

        @Test
        fun `changing a managed field is invalid`() =
            suspendTest {
                for (input in listOf(
                    LlmInput(model = "other"),
                    LlmInput(apiKey = "x"),
                    LlmInput(provider = "anthropic"),
                    LlmInput(headers = emptyMap()),
                    LlmInput(credential = CredentialMode.NONE),
                )) {
                    val e = assertFailsWith<DomainException> { asCaller(admin) { llmSettings.updateLlm(input) } }
                    assertEquals("invalid", e.code)
                    assertTrue(e.message!!.contains("set by the environment"), e.message)
                }
            }

        @Test
        fun `fields that the environment does not set stay editable`() =
            suspendTest {
                val v =
                    asCaller(
                        admin,
                    ) { llmSettings.updateLlm(LlmInput(effort = "low", tokenParams = mapOf("audience" to "gw"), enabled = true)) }
                assertEquals("low", v.effort)
                assertEquals(mapOf("audience" to "gw"), v.tokenParams)
                assertEquals("gateway-model", v.model)
                assertTrue(v.ready)
            }

        @Test
        fun `generic OAuth 2 variables fill the settings and no provider-specific variable is read`() {
            val e =
                MaydayProperties
                    .Llm(
                        credential = "oauth2",
                        issuer = "https://idp.example.com/realms/acme",
                        grant = "token-exchange",
                        clientAuth = "post",
                        assertionFile = "/var/run/secrets/mayday/workload-identity/token",
                        scope = "gateway.invoke",
                        tokenParams = "audience=https://gateway.example.com, resource=https://gateway.example.com/",
                    ).environment()
            assertEquals(CredentialMode.OAUTH2, e.credential)
            assertEquals("https://idp.example.com/realms/acme", e.issuer)
            assertEquals(OAuthGrant.TOKEN_EXCHANGE, e.grant)
            assertEquals(ClientAuth.POST, e.clientAuth)
            assertEquals(mapOf("audience" to "https://gateway.example.com", "resource" to "https://gateway.example.com/"), e.tokenParams)
            assertNull(e.tokenUrl)
            assertTrue(listOf("issuer", "grant", "clientAuth", "tokenParams").all { it in e.managedFields })
            assertNull(MaydayProperties.Llm(credential = "oauth2").environment().clientId, "no fallback to platform variables")
            assertEquals(mapOf("x-a" to "1", "x-b" to "two=2"), MaydayProperties.parsePairs("x-a=1, x-b=two=2", "X"))
        }

        @Test
        fun `invalid OAuth 2 variables fail at startup`() {
            assertFailsWith<IllegalArgumentException> { MaydayProperties.Llm(grant = "password").environment() }
            assertFailsWith<IllegalArgumentException> { MaydayProperties.Llm(clientAuth = "jwt").environment() }
            assertFailsWith<IllegalArgumentException> { MaydayProperties.Llm(tokenParams = "client_secret=x").environment() }
        }

        @Test
        fun `token parameters and issuer are validated and stored`() =
            suspendTest {
                assertFailsWith<Invalid> { asCaller(admin) { llmSettings.updateLlm(LlmInput(tokenParams = mapOf("scope" to "x"))) } }
                assertFailsWith<Invalid> { asCaller(admin) { llmSettings.updateLlm(LlmInput(issuer = "not a url")) } }
                val v =
                    asCaller(
                        admin,
                    ) { llmSettings.updateLlm(LlmInput(tokenParams = mapOf("audience" to "gw"), clientAuth = ClientAuth.POST)) }
                assertEquals(mapOf("audience" to "gw"), v.tokenParams)
                assertEquals(ClientAuth.POST, v.clientAuth)
            }
    }
