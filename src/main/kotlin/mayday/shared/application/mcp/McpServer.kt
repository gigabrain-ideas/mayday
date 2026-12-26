package mayday.shared.application.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.primary.ToolCalls
import mayday.organization.domain.model.Principal
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.secondary.SpanScope
import mayday.shared.domain.secondary.Telemetry
import java.util.logging.Level
import java.util.logging.Logger

/** MCP server (JSON-RPC 2.0). Transport independent: the HTTP adapter feeds it request bodies. */
class McpServer(
    private val tools: ToolCalls,
    private val version: String,
    private val telemetry: Telemetry = Telemetry.noop,
) {
    companion object {
        const val PROTOCOL = "2025-11-25"
        private val log = Logger.getLogger("mayday.mcp")
        val SUPPORTED = setOf("2025-11-25", "2025-06-18", "2025-03-26")
        const val INSTRUCTIONS =
            "Mayday incident management. Read tools are always available. Write tools follow the RBAC of the identity in the token; " +
                "when you act for a person, use the delegated token Mayday gave you. Write access can be turned off per team by the 'mcp.write_enabled' setting."
    }

    /** Returns null for notifications. */
    suspend fun handle(
        principal: Principal,
        body: JsonElement,
    ): JsonElement? =
        when (body) {
            is JsonArray -> buildJsonArray { body.forEach { m -> handleOne(principal, m)?.let { add(it) } } }.takeIf { it.isNotEmpty() }
            else -> handleOne(principal, body)
        }

    private suspend fun handleOne(
        principal: Principal,
        msg: JsonElement,
    ): JsonElement? {
        val o = msg as? JsonObject ?: return error(JsonNull, -32600, "Invalid request")
        val id = o["id"]
        val method = (o["method"] as? JsonPrimitive)?.content ?: return error(id ?: JsonNull, -32600, "Invalid request")
        if (id == null) return null
        val params = o["params"] as? JsonObject ?: JsonObject(emptyMap())
        val tool = if (method == "tools/call") (params["name"] as? JsonPrimitive)?.content else null
        val meta = params["_meta"] as? JsonObject
        val attributes =
            mapOf(
                "mcp.method.name" to method,
                "jsonrpc.request.id" to (id as? JsonPrimitive)?.content,
                "mayday.actor.kind" to principal.actor.kind.name,
                "mayday.actor.delegated" to principal.isDelegated,
                "mayday.run.id" to principal.runId,
                Telemetry.PARENT to (meta?.get("traceparent") as? JsonPrimitive)?.content,
            ) + if (tool == null) emptyMap() else mapOf("gen_ai.operation.name" to "execute_tool", "gen_ai.tool.name" to tool)
        return telemetry.span(if (tool == null) method else "tools/call $tool", attributes) { span ->
            val out =
                try {
                    dispatch(principal, id, method, params, span)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DomainException) {
                    error(id, -32603, e.message ?: e.code)
                } catch (e: Exception) {
                    log.log(Level.SEVERE, "MCP request failed", e)
                    error(id, -32603, "Something went wrong. The error is logged.")
                }
            (out["error"] as? JsonObject)?.let { e ->
                span.set("error.type", (e["code"] as? JsonPrimitive)?.content)
                span.fail((e["message"] as? JsonPrimitive)?.content.orEmpty().take(500))
            }
            out
        }
    }

    private suspend fun dispatch(
        principal: Principal,
        id: JsonElement,
        method: String,
        params: JsonObject,
        span: SpanScope,
    ): JsonObject =
        when (method) {
            "initialize" -> {
                result(
                    id,
                    buildJsonObject {
                        val asked = (params["protocolVersion"] as? JsonPrimitive)?.content
                        put("protocolVersion", if (asked in SUPPORTED) asked else PROTOCOL)
                        putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
                        putJsonObject("serverInfo") {
                            put("name", "mayday")
                            put("title", "Mayday! Mayday!")
                            put("version", version)
                        }
                        put("instructions", INSTRUCTIONS)
                    },
                )
            }

            "ping" -> {
                result(id, JsonObject(emptyMap()))
            }

            "tools/list" -> {
                val visible = tools.tools(principal, internal = false)
                result(
                    id,
                    buildJsonObject {
                        putJsonArray("tools") {
                            visible.forEach { t ->
                                add(
                                    buildJsonObject {
                                        put("name", t.name)
                                        put("description", t.description)
                                        put("inputSchema", t.inputSchema)
                                        putJsonObject("annotations") {
                                            put("readOnlyHint", t.access == ToolAccess.READ)
                                            put("destructiveHint", false)
                                        }
                                    },
                                )
                            }
                        }
                    },
                )
            }

            "tools/call" -> {
                val name = (params["name"] as? JsonPrimitive)?.content
                if (name == null) {
                    error(id, -32602, "Missing tool name")
                } else {
                    callTool(principal, id, name, params["arguments"] as? JsonObject ?: JsonObject(emptyMap()), span)
                }
            }

            "resources/list" -> {
                result(id, buildJsonObject { putJsonArray("resources") {} })
            }

            "prompts/list" -> {
                result(id, buildJsonObject { putJsonArray("prompts") {} })
            }

            else -> {
                error(id, -32601, "Method not found: $method")
            }
        }

    private suspend fun callTool(
        principal: Principal,
        id: JsonElement,
        name: String,
        args: JsonObject,
        span: SpanScope,
    ): JsonObject {
        if (telemetry.captureContent) span.set("gen_ai.tool.call.arguments", args.toString().take(8000))
        val out = tools.call(principal, name, args, internal = false)
        if (!out.visible) return error(id, -32602, "Unknown tool or not allowed: $name")
        if (out.isError) {
            span.fail(out.content.take(500))
            span.set("error.type", out.code ?: "tool_error")
        }
        return result(
            id,
            buildJsonObject {
                putJsonArray("content") {
                    add(
                        buildJsonObject {
                            put("type", "text")
                            put("text", out.content)
                        },
                    )
                }
                put("isError", out.isError)
            },
        )
    }

    private fun result(
        id: JsonElement,
        r: JsonObject,
    ) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", r)
    }

    private fun error(
        id: JsonElement,
        code: Int,
        message: String,
    ) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }
}
