package mayday.infrastructure.json

import mayday.agents.domain.model.RunSubject
import mayday.agents.ports.secondary.SubjectRenderer
import org.springframework.stereotype.Component

/** The built-in agent reads the subject as the same JSON that external agents receive. */
@Component
class JsonSubjectRenderer : SubjectRenderer {
    override fun render(subject: RunSubject): String = subject.toJson().toString()
}
