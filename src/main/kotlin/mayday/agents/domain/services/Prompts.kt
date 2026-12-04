package mayday.agents.domain.services

import mayday.agents.domain.model.AgentAction

/**
 * The instructions of an agent, from `prompts/` on the classpath: the general system prompt, then the guidance of the task,
 * then the runbook rules of a run that follows a runbook, then the instructions of the organization.
 */
object Prompts {
    const val DATA_TAG = "subject_data"

    val general: String = load("system")
    val procedure: String = load("procedure")
    private val guidance: Map<AgentAction, String> = AgentAction.entries.associateWith { load(it.name.lowercase()) }

    fun guidance(action: AgentAction): String = guidance.getValue(action)

    fun system(
        action: AgentAction,
        followsRunbook: Boolean,
        organization: String,
    ): String =
        buildList {
            add(general)
            add(guidance(action))
            if (followsRunbook) add(procedure)
            if (organization.isNotBlank()) add("Instructions of the organization:\n${organization.trim()}")
        }.joinToString("\n\n")

    private fun load(name: String): String =
        Prompts::class.java.getResourceAsStream("/prompts/$name.md")?.use { it.readBytes().decodeToString().trim() }
            ?: error("The prompt resource prompts/$name.md is missing")
}
