package mayday.agents.domain.services

import kotlinx.coroutines.CancellationException
import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.secondary.LlmProvider
import mayday.agents.domain.secondary.SubjectRenderer
import mayday.shared.domain.secondary.Telemetry
import org.springframework.stereotype.Service

/**
 * The built-in agent of Mayday. It works on the task that [AgentBuilder] set up: the task goes to the LLM, the tool calls go to the
 * tools that the agent found, until the LLM gives its result. The LLM and the tools are ports.
 */
@Service
class AgentHarness(
    private val llm: LlmProvider,
    private val telemetry: Telemetry,
    private val renderer: SubjectRenderer,
) {
    private val maxTurns = 24

    /** Works until the LLM gives its result, or until [active] is false: a person cancelled the run, for example. */
    suspend fun run(
        task: AgentTask,
        active: suspend () -> Boolean,
    ): String {
        val tools = task.tools.tools(task.principal, internal = true)
        val messages = mutableListOf(LlmMessage(LlmRole.USER, listOf(LlmBlock.Text(task.task), LlmBlock.Text(untrusted(task)))))
        var result = ""
        repeat(maxTurns) {
            if (!active()) return result
            val resp = llm.complete(LlmRequest(task.instructions, messages, tools))
            messages += resp.message
            val text =
                resp.message.blocks
                    .filterIsInstance<LlmBlock.Text>()
                    .joinToString("\n") { it.text }
                    .trim()
            if (text.isNotEmpty()) result = text
            when (resp.stopReason) {
                StopReason.TOOL_USE -> {
                    messages +=
                        LlmMessage(
                            LlmRole.USER,
                            resp.message.blocks
                                .filterIsInstance<LlmBlock.ToolUse>()
                                .map {
                                    if (!active()) return result
                                    callTool(task, it)
                                },
                        )
                }

                StopReason.REFUSAL -> {
                    throw IllegalStateException("The model declined this request")
                }

                StopReason.MAX_TOKENS -> {
                    return result.ifEmpty { "The response reached the token limit." }
                }

                else -> {
                    return result
                }
            }
        }
        return result.ifEmpty { "Stopped after $maxTurns steps." }
    }

    private suspend fun callTool(
        task: AgentTask,
        use: LlmBlock.ToolUse,
    ): LlmBlock.ToolResult =
        telemetry.span(
            "execute_tool ${use.name}",
            mapOf(
                "gen_ai.operation.name" to "execute_tool",
                "gen_ai.tool.name" to use.name,
                "gen_ai.tool.call.id" to use.id,
            ),
        ) { span ->
            if (telemetry.captureContent) span.set("gen_ai.tool.call.arguments", use.input.toString().take(8000))
            val outcome =
                try {
                    task.tools.call(task.principal, use.name, use.input, internal = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: BudgetDepletedError) {
                    ToolOutcome(e.message ?: "The budget of the tool is depleted", true)
                } catch (e: Exception) {
                    ToolOutcome(e.message ?: "Tool failed", true)
                }
            if (outcome.isError) span.fail(outcome.content.take(500))
            span.set("mayday.tool.error", outcome.isError)
            LlmBlock.ToolResult(use.id, outcome.content.take(60_000), outcome.isError)
        }

    /** Subject data comes from alert sources and people. '<' and '>' are JSON-escaped, so the data cannot close the tag. */
    private fun untrusted(task: AgentTask): String {
        val json = renderer.render(task.subject).replace("<", "\\u003c").replace(">", "\\u003e")
        return "<${Prompts.DATA_TAG}>\n$json\n</${Prompts.DATA_TAG}>"
    }
}
