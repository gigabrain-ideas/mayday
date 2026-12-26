package mayday.agents.domain.primary

import mayday.agents.domain.model.ToolSpec
import mayday.organization.domain.model.Principal
import mayday.policy.domain.model.Scope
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

    /**
     * External callers change data only when MCP write access is on for every team of the data now and every team that they
     * [requested] for it. Data without a team follows the organization.
     */
    suspend fun requireWrite(
        teamIds: List<UUID>,
        internal: Boolean,
        requested: List<UUID> = emptyList(),
    )

    /** External callers change the settings of a team only when MCP write access is on for that team. The other levels follow the organization. */
    suspend fun requireSettingWrite(
        scope: Scope,
        scopeId: UUID?,
        internal: Boolean,
    )
}
