package mayday.agents.infrastructure.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.LlmApi
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolSpec
import mayday.agents.infrastructure.llm.BudgetExhausted
import mayday.agents.infrastructure.llm.FakeGateway
import mayday.agents.infrastructure.llm.LlmProviders
import mayday.agents.infrastructure.llm.RetryPolicy
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.secondary.inmemory.RotatingCredential
import mayday.shared.infrastructure.credentials.GatewayAuth
import mayday.shared.infrastructure.credentials.GatewayError
import mayday.suspendTest
import java.net.ServerSocket
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal const val TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

/** LLM provider contract: gateway identity, 401 refresh, 429 budget refusal, bounded retries, tool round trip, usage. */
abstract class LlmClientContract {
    abstract val api: LlmApi
    abstract val prefix: String
    abstract val endpoint: String

    abstract fun text(
        text: String,
        input: Long = 11,
        output: Long = 7,
        model: String = "gw-model-1",
    ): String

    abstract fun toolCall(
        id: String,
        name: String,
        argumentsJson: String,
    ): String

    abstract fun toolResult(body: JsonObject): Pair<String, String>?

    abstract fun toolNames(body: JsonObject): List<String>

    protected val gateway = FakeGateway()
    protected val credential = RotatingCredential()
    private val telemetry =
        object : Telemetry by Telemetry.noop {
            override fun propagationHeaders() = mapOf("traceparent" to TRACEPARENT)
        }

    @AfterTest
    fun stop() = gateway.close()

    protected fun provider(
        style: AuthStyle = AuthStyle.BEARER,
        baseUrl: String = gateway.base + prefix,
    ): LlmClient =
        LlmProviders(telemetry, RetryPolicy(2, Duration.ofMillis(1), Duration.ofMillis(50))).create(
            LlmConfig(provider = api.id, model = "test-model", baseUrl = baseUrl),
            GatewayAuth(style, credential, mapOf("x-company-agent-id" to "agent-42", "x-company-tenant" to "sre")),
        )

    protected val ask = LlmRequest("You help.", listOf(LlmMessage(LlmRole.USER, listOf(LlmBlock.Text("Hello")))), emptyList())

    private fun ok(t: String = "Hi") = FakeGateway.Reply(200, text(t))

    @Test
    fun `api key style sends only x-api-key with the identity headers`() =
        suspendTest {
            gateway.reply(ok())
            provider(AuthStyle.API_KEY).complete(ask)
            val r = gateway.requests.single()
            assertEquals(prefix + endpoint, r.path)
            assertEquals(listOf("token-gen-1"), r.header("x-api-key"))
            assertEquals(emptyList(), r.header("authorization"))
            assertEquals(listOf("agent-42"), r.header("x-company-agent-id"))
            assertEquals(listOf("sre"), r.header("x-company-tenant"))
            assertEquals(listOf(TRACEPARENT), r.header("traceparent"))
        }

    @Test
    fun `bearer style sends only Authorization with the identity headers`() =
        suspendTest {
            gateway.reply(ok())
            provider(AuthStyle.BEARER).complete(ask)
            val r = gateway.requests.single()
            assertEquals(listOf("Bearer token-gen-1"), r.header("authorization"))
            assertEquals(emptyList(), r.header("x-api-key"))
            assertEquals(listOf("agent-42"), r.header("x-company-agent-id"))
            assertEquals(listOf(TRACEPARENT), r.header("traceparent"))
        }

    @Test
    fun `without a credential no auth header goes out`() =
        suspendTest {
            gateway.reply(ok())
            LlmProviders(telemetry)
                .create(
                    LlmConfig(provider = api.id, model = "test-model", baseUrl = gateway.base + prefix),
                    GatewayAuth(AuthStyle.API_KEY, null, mapOf("x-company-agent-id" to "agent-42")),
                ).complete(ask)
            val r = gateway.requests.single()
            assertEquals(emptyList(), r.header("authorization"))
            assertEquals(emptyList(), r.header("x-api-key"))
            assertEquals(listOf("agent-42"), r.header("x-company-agent-id"))
        }

    @Test
    fun `a rotated token goes out on the next call with the same provider`() =
        suspendTest {
            gateway.reply(ok(), ok())
            val p = provider()
            p.complete(ask)
            credential.generation = 5
            p.complete(ask)
            assertEquals(listOf("Bearer token-gen-1", "Bearer token-gen-5"), gateway.requests.map { it.header("authorization").single() })
        }

    @Test
    fun `401 refreshes the token once and retries once`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(401, """{"error":{"message":"expired"}}"""), ok("after refresh"))
            val resp = provider().complete(ask)
            assertEquals("after refresh", (resp.message.blocks.single() as LlmBlock.Text).text)
            assertEquals(1, credential.invalidations)
            assertEquals(listOf("Bearer token-gen-1", "Bearer token-gen-2"), gateway.requests.map { it.header("authorization").single() })
        }

    @Test
    fun `a second 401 fails without a loop`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(401), FakeGateway.Reply(401), ok())
            val e = assertFailsWith<GatewayError> { provider().complete(ask) }
            assertEquals(401, e.status)
            assertEquals(2, gateway.requests.size)
        }

    @Test
    fun `429 throws BudgetExhausted and only one request reaches the gateway`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(429, """{"error":{"message":"budget used up"}}""", mapOf("Retry-After" to "7")), ok())
            val e = assertFailsWith<BudgetExhausted> { provider().complete(ask) }
            assertEquals(Duration.ofSeconds(7), e.retryAfter)
            assertEquals(1, gateway.requests.size)
            assertEquals(0, credential.invalidations)
        }

    @Test
    fun `429 reads the cooldown from retry-after-ms, rate limit reset headers and the JSON body`() =
        suspendTest {
            val cases =
                listOf(
                    mapOf("retry-after-ms" to "2500") to "" to Duration.ofMillis(2500),
                    mapOf("x-ratelimit-reset-requests" to "1s", "x-ratelimit-reset-tokens" to "6m0s") to "" to Duration.ofMinutes(6),
                    emptyMap<String, String>() to """{"error":{"type":"rate_limit","retry_after":90}}""" to Duration.ofSeconds(90),
                )
            for ((input, expected) in cases) {
                val (headers, body) = input
                gateway.reply(FakeGateway.Reply(429, body, headers))
                assertEquals(expected, assertFailsWith<BudgetExhausted> { provider().complete(ask) }.retryAfter, "$headers $body")
            }
        }

    @Test
    fun `429 without a stated cooldown has no retryAfter, so the agent applies its default`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(429, """{"error":{"message":"retry in 5 seconds"}}"""), ok())
            assertNull(assertFailsWith<BudgetExhausted> { provider().complete(ask) }.retryAfter, "message text is never read")
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `503 is retried at most twice then fails`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(503), FakeGateway.Reply(503), FakeGateway.Reply(503), ok())
            val e = assertFailsWith<GatewayError> { provider().complete(ask) }
            assertEquals(503, e.status)
            assertEquals(3, gateway.requests.size)
        }

    @Test
    fun `a transient 502 recovers on retry with fresh headers`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(502), ok("recovered"))
            val resp = provider().complete(ask)
            assertEquals(StopReason.END, resp.stopReason)
            assertEquals(2, gateway.requests.size)
            assertTrue(gateway.requests.all { it.header("authorization") == listOf("Bearer token-gen-1") })
        }

    @Test
    fun `503 with a long Retry-After is not retried`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(503, "{}", mapOf("Retry-After" to "120")), ok())
            assertFailsWith<GatewayError> { provider().complete(ask) }
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `other errors fail at once and the message carries no secret`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(400, """{"error":{"message":"rejected token-gen-1 for agent"}}"""), ok())
            val e = assertFailsWith<GatewayError> { provider(AuthStyle.API_KEY).complete(ask) }
            assertEquals(400, e.status)
            assertFalse(e.message!!.contains("token-gen-1"))
            assertTrue(e.message!!.contains("rejected"))
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `an unreachable gateway fails with status 0`() =
        suspendTest {
            val port = ServerSocket(0).use { it.localPort }
            val e = assertFailsWith<GatewayError> { provider(baseUrl = "http://127.0.0.1:$port$prefix").complete(ask) }
            assertEquals(0, e.status)
        }

    @Test
    fun `usage and model are mapped`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(200, text("Hi", input = 120, output = 33, model = "gw-model-2")))
            val resp = provider().complete(ask)
            assertEquals(120, resp.usage.inputTokens)
            assertEquals(33, resp.usage.outputTokens)
            assertEquals("gw-model-2", resp.model)
        }

    @Test
    fun `a base URL with a trailing slash keeps its path prefix`() =
        suspendTest {
            gateway.reply(ok())
            provider(baseUrl = gateway.base + prefix + "/").complete(ask)
            assertEquals(prefix + endpoint, gateway.requests.single().path)
        }

    @Test
    fun `tool use round trip`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(200, toolCall("call_1", "get_incident", """{"key":"INC-7"}""")), ok("INC-7 is resolved"))
            val tool =
                ToolSpec(
                    "get_incident",
                    "Reads an incident",
                    Json.parseToJsonElement("""{"type":"object","properties":{"key":{"type":"string"}},"required":["key"]}""").jsonObject,
                    ToolAccess.READ,
                )
            val p = provider()
            val first = p.complete(ask.copy(tools = listOf(tool)))
            assertEquals(StopReason.TOOL_USE, first.stopReason)
            val use =
                first.message.blocks
                    .filterIsInstance<LlmBlock.ToolUse>()
                    .single()
            assertEquals("call_1", use.id)
            assertEquals("get_incident", use.name)
            assertEquals("INC-7", use.input["key"]!!.jsonPrimitive.content)
            assertEquals(listOf("get_incident"), toolNames(gateway.requests[0].json))

            val history =
                ask.messages + first.message + LlmMessage(LlmRole.USER, listOf(LlmBlock.ToolResult("call_1", "resolved at 10:02", false)))
            val second = p.complete(ask.copy(messages = history, tools = listOf(tool)))
            assertEquals(StopReason.END, second.stopReason)
            assertEquals("INC-7 is resolved", (second.message.blocks.single() as LlmBlock.Text).text)
            assertEquals("call_1" to "resolved at 10:02", toolResult(gateway.requests[1].json))
        }
}
