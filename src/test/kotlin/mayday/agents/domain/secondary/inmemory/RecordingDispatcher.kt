package mayday.agents.domain.secondary.inmemory

import mayday.Resettable
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.RunDispatch
import mayday.agents.domain.secondary.AgentDispatcher
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import java.util.concurrent.CopyOnWriteArrayList

@TestComponent
@Primary
class RecordingDispatcher :
    AgentDispatcher,
    Resettable {
    val sent = CopyOnWriteArrayList<Pair<Agent, RunDispatch>>()

    @Volatile var fail = false

    override fun reset() {
        sent.clear()
        fail = false
    }

    override suspend fun dispatch(
        agent: Agent,
        secret: String,
        dispatch: RunDispatch,
    ) {
        if (fail) throw IllegalStateException("endpoint down")
        sent += agent to dispatch
    }
}
