package mayday.agents.domain.model

data class ClaimedRun(val run: AgentRun, val delegatedToken: String? = null, val subject: RunSubject)
