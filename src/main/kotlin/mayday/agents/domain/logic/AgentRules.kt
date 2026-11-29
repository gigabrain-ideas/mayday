package mayday.agents.domain.logic

import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TokenScope
import java.net.URI

/** The token scopes of an agent that acts on its own. */
internal fun OrgRole.agentScopes(): Set<TokenScope> = when (this) {
    OrgRole.VIEWER -> setOf(TokenScope.READ)
    OrgRole.MEMBER -> setOf(TokenScope.READ, TokenScope.WRITE)
    OrgRole.ADMIN -> Principal.ALL
}

internal fun isHttpUrl(url: String, needsHost: Boolean = true): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme in setOf("http", "https") && (!needsHost || !uri.host.isNullOrBlank())
}
