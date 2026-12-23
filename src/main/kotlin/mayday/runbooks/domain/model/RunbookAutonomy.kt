package mayday.runbooks.domain.model

import mayday.policy.domain.model.Scope

/** Whether agents follow the approved runbooks of a team alone. */
data class RunbookAutonomy(
    val on: Boolean,
    /** The level above the team that keeps it off. Null: a team admin can turn it on. */
    val lockedBy: Scope? = null,
)
