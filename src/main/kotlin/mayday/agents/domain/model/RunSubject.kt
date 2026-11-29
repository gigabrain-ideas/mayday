package mayday.agents.domain.model

import mayday.runbooks.domain.model.Runbook

/** The incident or alert that a run works on. A runbook run also carries the runbook, so the agent receives the procedure and its allowed tools. */
sealed interface RunSubject {
    val runbook: Runbook?
}
