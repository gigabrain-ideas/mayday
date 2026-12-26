package mayday.shared.application.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.primary.ToolCalls
import mayday.organization.domain.model.Principal
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.inmemory.RecordingTelemetry
import mayday.suspendTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What an MCP client and an operator read when a tool call goes wrong. */
class McpServerContractTest {
    private val telemetry = RecordingTelemetry()

    private suspend fun call(
        name: JsonElement = JsonPrimitive("get_incident"),
        answer: () -> ToolOutcome,
    ): JsonObject {
        val tools =
            object : ToolCalls {
                override suspend fun tools(
                    principal: Principal,
                    internal: Boolean,
                ) = emptyList<ToolSpec>()

                override suspend fun call(
                    principal: Principal,
                    name: String,
                    args: JsonObject,
                    internal: Boolean,
                ) = answer()

                override suspend fun refused(
                    principal: Principal,
                    name: String,
                    args: JsonObject,
                    internal: Boolean,
                    visible: Boolean,
                ) = Unit
            }
        val request =
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "tools/call")
                putJsonObject("params") { put("name", name) }
            }
        return McpServer(tools, "test", telemetry).handle(Principal.system, request)!!.jsonObject
    }

    private fun JsonObject.rpcError() =
        getValue("error").jsonObject.let { it.getValue("code").jsonPrimitive.int to it.getValue("message").jsonPrimitive.content }

    private fun errorType() =
        telemetry.spans
            .single()
            .attributes["error.type"]

    @Test
    fun `an unexpected error tells the MCP client nothing about the inside of Mayday`() =
        suspendTest {
            val out = call { throw IllegalStateException("connection to db-1.internal refused") }

            assertEquals(-32603 to "Something went wrong. The error is logged.", out.rpcError())
        }

    @Test
    fun `an error of the domain keeps its message for the MCP client`() =
        suspendTest {
            assertEquals(-32603 to "The budget is used up", call { throw Unavailable("The budget is used up") }.rpcError())
        }

    @Test
    fun `the trace of a failed tool call has the error code and never a word of the message`() =
        suspendTest {
            call { ToolOutcome("timeout: no answer", true, "locked") }
            assertEquals("locked", errorType())
        }

    @Test
    fun `the trace of a failed tool call without an error code says tool_error`() =
        suspendTest {
            call { ToolOutcome("timeout: no answer", true) }
            assertEquals("tool_error", errorType())
        }

    @Test
    fun `a tool name that is not text is a missing tool name`() =
        suspendTest {
            assertEquals(-32602 to "Missing tool name", call(JsonArray(emptyList())) { ToolOutcome("never") }.rpcError())
        }
}
