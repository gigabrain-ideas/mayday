package mayday.agents.domain.services

import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope

/** The token scopes of an agent that acts on its own. */
internal fun OrgRole.agentScopes(): Set<TokenScope> =
    when (this) {
        OrgRole.VIEWER -> setOf(TokenScope.READ)
        OrgRole.MEMBER -> setOf(TokenScope.READ, TokenScope.WRITE)
        OrgRole.ADMIN -> Principal.ALL
    }
