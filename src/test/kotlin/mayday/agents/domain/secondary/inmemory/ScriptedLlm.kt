package mayday.agents.domain.secondary.inmemory

import mayday.Resettable
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.StopReason
import mayday.agents.infrastructure.llm.LlmClient
import mayday.agents.infrastructure.llm.LlmClientFactory
import mayday.agents.infrastructure.llm.LlmCompletion
import mayday.shared.domain.model.Ids
import mayday.shared.infrastructure.credentials.GatewayAuth
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import java.util.concurrent.CopyOnWriteArrayList

/** Scripted LLM: returns the queued responses in order and records the requests. */
@TestComponent
@Primary
class ScriptedLlm :
    LlmClient,
    LlmClientFactory,
    Resettable {
    val requests = CopyOnWriteArrayList<LlmRequest>()
    val script = ArrayDeque<(LlmRequest) -> LlmResponse>()
    val auths = CopyOnWriteArrayList<GatewayAuth>()

    /** When set, every call waits for it, like a slow or hanging gateway. */
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override fun create(
        config: LlmConfig,
        auth: GatewayAuth,
    ) = this.also { auths += auth }

    override suspend fun complete(request: LlmRequest): LlmCompletion {
        requests += request
        gate?.await()
        val next = synchronized(script) { script.removeFirstOrNull() } ?: return LlmCompletion(text("done"))
        return LlmCompletion(next(request))
    }

    fun toolCall(
        name: String,
        input: kotlinx.serialization.json.JsonObject,
    ) = synchronized(script) {
        script.addLast {
            LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.ToolUse(Ids.new().toString(), name, input))), StopReason.TOOL_USE)
        }
    }

    override fun reset() {
        requests.clear()
        synchronized(script) { script.clear() }
        auths.clear()
        gate = null
    }

    fun answer(t: String) = synchronized(script) { script.addLast { text(t) } }

    fun fail(e: Exception) = synchronized(script) { script.addLast { throw e } }

    private fun text(t: String) = LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text(t))), StopReason.END)
}
