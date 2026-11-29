package mayday.agents

import java.util.concurrent.CopyOnWriteArrayList

class RecordingDispatcher : AgentDispatcher {
    val sent = CopyOnWriteArrayList<Pair<AgentConfig, DispatchPayload>>()
    @Volatile var fail = false

    override suspend fun dispatch(agent: AgentConfig, secret: String, payload: DispatchPayload) {
        if (fail) throw IllegalStateException("endpoint down")
        sent += agent to payload
    }
}
