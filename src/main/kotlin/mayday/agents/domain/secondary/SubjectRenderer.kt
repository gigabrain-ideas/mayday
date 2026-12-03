package mayday.agents.domain.secondary

import mayday.agents.domain.model.RunSubject

/** Writes the subject of a run as text for the prompt of the built-in agent. */
fun interface SubjectRenderer {
    fun render(subject: RunSubject): String
}
