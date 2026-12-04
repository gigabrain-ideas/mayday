package mayday.agents.infrastructure.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.agents.domain.model.LlmApi
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.StopReason
import mayday.agents.infrastructure.llm.FakeGateway
import mayday.suspendTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenAiProviderContractTest : LlmClientContract() {
    override val api = LlmApi.OPENAI
    override val prefix = "/gw/openai/v1"
    override val endpoint = "/chat/completions"

    override fun text(
        text: String,
        input: Long,
        output: Long,
        model: String,
    ) =
        """{"id":"c1","object":"chat.completion","model":"$model","choices":[{"index":0,"message":{"role":"assistant","content":"$text","refusal":null},"finish_reason":"stop"}],"usage":{"prompt_tokens":$input,"completion_tokens":$output,"total_tokens":${input + output}}}"""

    override fun toolCall(
        id: String,
        name: String,
        argumentsJson: String,
    ) =
        """{"id":"c2","object":"chat.completion","model":"gw-model-1","choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[{"id":"$id","type":"function","function":{"name":"$name","arguments":${Json.encodeToString(
            JsonPrimitive.serializer(),
            JsonPrimitive(argumentsJson),
        )}}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":5,"completion_tokens":5}}"""

    override fun toolResult(body: JsonObject): Pair<String, String>? {
        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals("system", messages.first()["role"]!!.jsonPrimitive.content)
        val call =
            messages
                .first { it["role"]!!.jsonPrimitive.content == "assistant" }["tool_calls"]!!
                .jsonArray
                .single()
                .jsonObject
        assertEquals("call_1", call["id"]!!.jsonPrimitive.content)
        val tool = messages.lastOrNull { it["role"]!!.jsonPrimitive.content == "tool" } ?: return null
        return tool["tool_call_id"]!!.jsonPrimitive.content to tool["content"]!!.jsonPrimitive.content
    }

    override fun toolNames(body: JsonObject) =
        body["tools"]!!.jsonArray.map {
            assertEquals("function", it.jsonObject["type"]!!.jsonPrimitive.content)
            it.jsonObject["function"]!!
                .jsonObject["name"]!!
                .jsonPrimitive.content
        }

    @Test
    fun `the request sets max_completion_tokens and no reasoning parameter`() =
        suspendTest {
            gateway.reply(FakeGateway.Reply(200, text("Hi")))
            provider().complete(ask)
            val body = gateway.requests.single().json
            assertEquals(16000, body["max_completion_tokens"]!!.jsonPrimitive.content.toLong())
            assertNull(body["reasoning_effort"])
            assertNull(body["reasoning"])
            assertNull(body["tools"])
        }

    @Test
    fun `invalid tool arguments become an empty object and finish reasons map`() =
        suspendTest {
            gateway.reply(
                FakeGateway.Reply(200, toolCall("c9", "get_incident", "{not json")),
                FakeGateway.Reply(200, text("x").replace("\"stop\"", "\"length\"")),
                FakeGateway.Reply(200, text("x").replace("\"stop\"", "\"content_filter\"")),
            )
            val p = provider()
            val use =
                p
                    .complete(ask)
                    .message.blocks
                    .filterIsInstance<LlmBlock.ToolUse>()
                    .single()
            assertEquals(JsonObject(emptyMap()), use.input)
            assertEquals(StopReason.MAX_TOKENS, p.complete(ask).stopReason)
            assertEquals(StopReason.REFUSAL, p.complete(ask).stopReason)
        }

    @Test
    fun `the raw assistant message is replayed with its exact arguments`() =
        suspendTest {
            gateway.reply(
                FakeGateway.Reply(200, toolCall("c3", "get_incident", """{"key": "INC-1"}""")),
                FakeGateway.Reply(200, text("done")),
            )
            val p = provider()
            val first = p.complete(ask)
            p.complete(
                ask.copy(
                    messages =
                        ask.messages + first.message + LlmMessage(LlmRole.USER, listOf(LlmBlock.ToolResult("c3", "ok", true))),
                ),
            )
            val messages =
                gateway.requests[1]
                    .json["messages"]!!
                    .jsonArray
                    .map { it.jsonObject }
            val args =
                messages[2]["tool_calls"]!!
                    .jsonArray
                    .single()
                    .jsonObject["function"]!!
                    .jsonObject["arguments"]!!
                    .jsonPrimitive.content
            assertEquals("""{"key": "INC-1"}""", args)
            assertEquals("Error: ok", messages[3]["content"]!!.jsonPrimitive.content)
            assertTrue(messages.none { (it["content"] as? JsonArray) != null })
        }
}
