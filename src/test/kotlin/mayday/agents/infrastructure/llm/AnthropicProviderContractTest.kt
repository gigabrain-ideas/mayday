package mayday.agents.infrastructure.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.LlmApi
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolSpec
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.credentials.GatewayAuth
import mayday.suspendTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnthropicProviderContractTest : LlmClientContract() {
    override val api = LlmApi.ANTHROPIC
    override val prefix = "/gw/anthropic"
    override val endpoint = "/v1/messages"

    override fun text(
        text: String,
        input: Long,
        output: Long,
        model: String,
    ) =
        """{"id":"msg_1","type":"message","role":"assistant","model":"$model","content":[{"type":"text","text":"$text"}],"stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":$input,"output_tokens":$output}}"""

    override fun toolCall(
        id: String,
        name: String,
        argumentsJson: String,
    ) =
        """{"id":"msg_2","type":"message","role":"assistant","model":"gw-model-1","content":[{"type":"text","text":"Reading."},{"type":"tool_use","id":"$id","name":"$name","input":$argumentsJson}],"stop_reason":"tool_use","stop_sequence":null,"usage":{"input_tokens":5,"output_tokens":5}}"""

    override fun toolResult(body: JsonObject): Pair<String, String>? {
        val messages = body["messages"]!!.jsonArray
        assertEquals(
            "tool_use",
            messages[1]
                .jsonObject["content"]!!
                .jsonArray
                .last()
                .jsonObject["type"]!!
                .jsonPrimitive.content,
        )
        val block =
            messages
                .last()
                .jsonObject["content"]!!
                .jsonArray
                .single()
                .jsonObject
        if (block["type"]?.jsonPrimitive?.content != "tool_result") return null
        val content =
            block["content"]!!.let { c ->
                (c as? JsonPrimitive)?.content
                    ?: c.jsonArray
                        .single()
                        .jsonObject["text"]!!
                        .jsonPrimitive.content
            }
        return block["tool_use_id"]!!.jsonPrimitive.content to content
    }

    override fun toolNames(body: JsonObject) = body["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    private fun anthropic(model: String) =
        LlmProviders(
            Telemetry.noop,
            RetryPolicy(0, Duration.ofMillis(1), Duration.ofMillis(1)),
        ).create(
            LlmConfig(provider = api.id, model = model, baseUrl = gateway.base + prefix),
            GatewayAuth(AuthStyle.API_KEY, credential, emptyMap()),
        )

    @Test
    fun `the request follows the Messages API with effort and tool schemas`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(200, text("Hi")))
            val tool =
                ToolSpec(
                    "get_incident",
                    "Read an incident",
                    buildJsonObject {
                        put("type", "object")
                        putJsonObject("properties") { putJsonObject("key") { put("type", "string") } }
                        putJsonArray("required") { add("key") }
                    },
                    ToolAccess.READ,
                )
            provider().complete(ask.copy(tools = listOf(tool)))
            val r = gateway.requests.single()
            assertEquals(listOf("2026-10-21"), r.header("anthropic-version"))
            assertEquals(emptyList(), r.header("anthropic-beta"))
            val body = r.json
            assertEquals("test-model", body["model"]!!.jsonPrimitive.content)
            assertEquals(16000, body["max_tokens"]!!.jsonPrimitive.content.toInt())
            assertEquals("You help.", body["system"]!!.jsonPrimitive.content)
            assertEquals("high", body["output_config"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
            assertNull(body["fallbacks"])
            val schema =
                body["tools"]!!
                    .jsonArray
                    .single()
                    .jsonObject["input_schema"]!!
                    .jsonObject
            assertEquals("object", schema["type"]!!.jsonPrimitive.content)
            assertEquals(listOf("key"), schema["required"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(
                "string",
                schema["properties"]!!
                    .jsonObject["key"]!!
                    .jsonObject["type"]!!
                    .jsonPrimitive.content,
            )
            assertEquals(
                listOf(
                    buildJsonObject {
                        put("type", "text")
                        put("text", "Hello")
                    },
                ),
                body["messages"]!!
                    .jsonArray
                    .single()
                    .jsonObject["content"]!!
                    .jsonArray
                    .toList(),
            )
        }

    @Test
    fun `models with server-side fallbacks ask for them`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(200, text("Hi")))
            anthropic("claude-opus-5-5").complete(ask)
            val r = gateway.requests.single()
            assertEquals(listOf("server-side-fallback-2026-07-01"), r.header("anthropic-beta"))
            assertEquals("default", r.json["fallbacks"]!!.jsonPrimitive.content)
        }

    @Test
    fun `the assistant content is replayed exactly, with blocks the adapter does not know`() =
        suspendTest {
            val content =
                """[{"type":"thinking","thinking":"check the deploy","signature":"sig=="},
                |{"type":"tool_use","id":"t1","name":"get_incident","input":{"key":"INC-1"}}]
                """.trimMargin()
            gateway.reply(
                FakeGateway.Reply(
                    200,
                    """{"id":"m","type":"message","role":"assistant","model":"m-1","content":$content,
                        |"stop_reason":"tool_use","usage":{"input_tokens":3,"output_tokens":2}}
                    """.trimMargin(),
                ),
                FakeGateway.Reply(200, text("done")),
            )
            val p = provider()
            val first = p.complete(ask)
            p.complete(
                ask.copy(
                    messages =
                        buildList {
                            addAll(this@AnthropicProviderContractTest.ask.messages)
                            add(first.message)
                            add(
                                LlmMessage(
                                    LlmRole.USER,
                                    listOf(LlmBlock.ToolResult("t1", "ok", true)),
                                ),
                            )
                        },
                ),
            )
            val messages =
                gateway.requests[1]
                    .json["messages"]!!
                    .jsonArray
                    .map { it.jsonObject }
            assertEquals(Json.parseToJsonElement(content), messages[1]["content"])
            val result = messages[2]["content"]!!.jsonArray.single().jsonObject
            assertEquals("t1", result["tool_use_id"]!!.jsonPrimitive.content)
            assertEquals(true, result["is_error"]!!.jsonPrimitive.content.toBoolean())
        }

    @Test
    fun `usage counts cached input and stop reasons map`() =
        suspendTest {
            gateway.reply(
                FakeGateway.Reply(
                    200,
                    """{"id":"m","type":"message","role":"assistant","model":"m-1","content":[{"type":"text","text":"x"}],"stop_reason":"max_tokens","usage":{"input_tokens":3,"output_tokens":2,"cache_read_input_tokens":10,"cache_creation_input_tokens":5}}""",
                ),
                FakeGateway.Reply(200, text("x").replace("end_turn", "refusal")),
            )
            val p = provider()
            val r = p.complete(ask)
            assertEquals(StopReason.MAX_TOKENS, r.stopReason)
            assertEquals(18, r.usage.inputTokens)
            assertEquals(2, r.usage.outputTokens)
            assertEquals("m-1", r.model)
            assertEquals(StopReason.REFUSAL, p.complete(ask).stopReason)
        }
}
