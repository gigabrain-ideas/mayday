package mayday.infrastructure.inmemory

import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import mayday.agents.GatewayAuth
import mayday.agents.LlmBlock
import mayday.agents.LlmConfig
import mayday.agents.LlmMessage
import mayday.agents.LlmProvider
import mayday.agents.LlmProviderFactory
import mayday.agents.LlmRequest
import mayday.agents.LlmResponse
import mayday.agents.LlmRole
import mayday.agents.StopReason
import java.util.concurrent.CopyOnWriteArrayList
import mayday.shared.domain.model.Ids

/** Scripted LLM: returns the queued responses in order and records the requests. */
@TestComponent
@Primary
class ScriptedLlm : LlmProvider, LlmProviderFactory {
    val requests = CopyOnWriteArrayList<LlmRequest>()
    val script = ArrayDeque<(LlmRequest) -> LlmResponse>()
    val auths = CopyOnWriteArrayList<mayday.agents.GatewayAuth>()

    /** When set, every call waits for it, like a slow or hanging gateway. */
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override fun create(config: mayday.agents.LlmConfig, auth: mayday.agents.GatewayAuth) = this.also { auths += auth }

    override suspend fun complete(request: LlmRequest): LlmResponse {
        requests += request
        gate?.await()
        val next = synchronized(script) { script.removeFirstOrNull() } ?: return text("done")
        return next(request)
    }

    fun toolCall(name: String, input: kotlinx.serialization.json.JsonObject) = synchronized(script) {
        script.addLast { LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.ToolUse(Ids.new(), name, input))), StopReason.TOOL_USE) }
    }

    fun answer(t: String) = synchronized(script) { script.addLast { text(t) } }

    fun fail(e: Exception) = synchronized(script) { script.addLast { throw e } }

    private fun text(t: String) = LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text(t))), StopReason.END)
}
