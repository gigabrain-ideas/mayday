package mayday.agents.domain.services

import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.primary.ToolPolicy
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.services.Access
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.primary.PolicyReader
import mayday.shared.domain.model.Forbidden
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class ToolPolicyService(
    private val policy: PolicyReader,
) : ToolPolicy {
    override suspend fun allows(
        by: Principal,
        tool: ToolSpec,
        internal: Boolean,
    ): Boolean =
        when {
            !tool.access.offeredTo(internal) -> false
            tool.admin -> Access.isAdmin(by)
            tool.agentOnly -> by.isAgent && !internal
            tool.opensIncident && automatic(by, internal) -> false
            tool.access == ToolAccess.WRITE -> by.role.rank >= OrgRole.MEMBER.rank && by.has(TokenScope.WRITE)
            else -> true
        }

    override suspend fun requireCall(
        by: Principal,
        tool: ToolSpec,
        internal: Boolean,
    ) {
        Access.requireRead(by)
        if (tool.opensIncident && automatic(by, internal)) {
            throw Forbidden("The built-in agent declares incidents only on behalf of a person. Add your findings to the current incident.")
        }
        if (!allows(by, tool, internal)) throw Forbidden()
    }

    override suspend fun requireWrite(
        teamIds: List<UUID>,
        internal: Boolean,
        requested: List<UUID>,
    ) {
        if (internal) return
        if (!policy.bool(Keys.MCP_WRITE, teamIds) || (requested.isNotEmpty() && !policy.bool(Keys.MCP_WRITE, requested))) {
            throw Forbidden("MCP write access is turned off for these teams. An administrator can turn on '${Keys.MCP_WRITE}'.")
        }
    }

    override suspend fun requireSettingWrite(
        scope: Scope,
        scopeId: UUID?,
        internal: Boolean,
    ) = requireWrite(if (scope == Scope.TEAM) listOfNotNull(scopeId) else emptyList(), internal)

    /**
     * The built-in agent without a person behind it runs an automatic task (analysis, remediation, postmortem).
     * It must not declare new incidents. External agents and the built-in agent on behalf of a person may.
     */
    private fun automatic(
        by: Principal,
        internal: Boolean,
    ) = internal && by.isAgent && !by.isDelegated
}
