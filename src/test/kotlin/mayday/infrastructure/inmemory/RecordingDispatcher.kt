package mayday.infrastructure.inmemory

import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import mayday.agents.AgentConfig
import mayday.agents.AgentDispatcher
import mayday.agents.DispatchPayload
import java.util.concurrent.CopyOnWriteArrayList

@TestComponent
@Primary
class RecordingDispatcher : AgentDispatcher {
    val sent = CopyOnWriteArrayList<Pair<AgentConfig, DispatchPayload>>()
    @Volatile var fail = false

    override suspend fun dispatch(agent: AgentConfig, secret: String, payload: DispatchPayload) {
        if (fail) throw IllegalStateException("endpoint down")
        sent += agent to payload
    }
}
