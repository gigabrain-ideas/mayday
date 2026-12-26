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

    /** What the agent does after it receives the webhook and before it answers. */
    @Volatile var beforeAnswer: suspend (RunDispatch) -> Unit = {}

    override fun reset() {
        sent.clear()
        fail = false
        beforeAnswer = {}
    }

    override suspend fun dispatch(
        agent: Agent,
        secret: String,
        dispatch: RunDispatch,
    ) {
        if (fail) throw IllegalStateException("endpoint down")
        sent += agent to dispatch
        beforeAnswer(dispatch)
    }
}
