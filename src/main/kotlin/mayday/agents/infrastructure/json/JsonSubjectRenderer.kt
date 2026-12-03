package mayday.agents.infrastructure.json

import mayday.agents.domain.model.RunSubject
import mayday.agents.domain.secondary.SubjectRenderer
import org.springframework.stereotype.Component
import mayday.shared.infrastructure.json.toJson

/** The built-in agent reads the subject as the same JSON that external agents receive. */
@Component
class JsonSubjectRenderer : SubjectRenderer {
    override fun render(subject: RunSubject): String = subject.toJson().toString()
}
