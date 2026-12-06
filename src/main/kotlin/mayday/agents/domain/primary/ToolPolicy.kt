package mayday.agents.domain.primary

import mayday.agents.domain.model.ToolSpec
import mayday.organization.domain.model.Principal
import java.util.UUID

/** Who sees and calls which Mayday tool: external agents over MCP, and the built-in agent ([internal]). */
interface ToolPolicy {
    suspend fun allows(
        by: Principal,
        tool: ToolSpec,
        internal: Boolean,
    ): Boolean

    /** Throws [mayday.shared.domain.model.Forbidden] when the caller must not call the tool. */
    suspend fun requireCall(
        by: Principal,
        tool: ToolSpec,
        internal: Boolean,
    )

    /** External callers change the data of a team only when an administrator turned on MCP write access for it. */
    suspend fun requireWrite(
        teamIds: List<UUID>,
        internal: Boolean,
    )
}
