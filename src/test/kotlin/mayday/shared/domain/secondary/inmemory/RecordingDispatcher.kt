package mayday.shared.domain.secondary.inmemory

import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import mayday.agents.domain.model.Agent
import mayday.agents.domain.secondary.AgentDispatcher
import mayday.agents.domain.model.RunDispatch
import java.util.concurrent.CopyOnWriteArrayList

@TestComponent
@Primary
class RecordingDispatcher : AgentDispatcher {
    val sent = CopyOnWriteArrayList<Pair<Agent, RunDispatch>>()
    @Volatile var fail = false

    override suspend fun dispatch(agent: Agent, secret: String, dispatch: RunDispatch) {
        if (fail) throw IllegalStateException("endpoint down")
        sent += agent to dispatch
    }
}
