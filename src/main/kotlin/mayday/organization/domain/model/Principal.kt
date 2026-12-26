package mayday.organization.domain.model

import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import org.springframework.security.core.GrantedAuthority
import java.util.UUID

/**
 * Who performs a request. [user] is the identity whose RBAC applies. When an agent acts on behalf of a user,
 * [actor] is the agent and [user] the delegating human. An agent that acts with its own identity has no user.
 * An agent that is a team member gets the rights of its role in that team ([agentTeams]).
 * An integration (Grafana, Alertmanager, a monitored app) is a machine identity named by its OAuth client: it has no user and only sends alerts.
 */
data class Principal(
    val actor: Actor,
    val user: User?,
    val agentRole: OrgRole?,
    val scopes: Set<TokenScope>,
    val runId: UUID? = null,
    val agentTeams: Map<UUID, TeamRole> = emptyMap(),
) {
    val role: OrgRole get() = user?.orgRole ?: agentRole ?: OrgRole.VIEWER

    /** The teams whose rules apply: those of the person, or those of an agent that acts with its own identity. */
    val teams: Map<UUID, TeamRole> get() = user?.teams ?: agentTeams

    /** The Spring Security authorities of the principal: its token scopes and its organization role. */
    val authorities: Set<GrantedAuthority> get() = scopes + role
    val isDelegated: Boolean get() = actor.kind == ActorKind.AGENT && user != null
    val isAgent: Boolean get() = actor.kind == ActorKind.AGENT

    /** The built-in agent on an automatic run (a run with no person behind it) opens no incident, neither directly nor with an alert. */
    val opensIncidents: Boolean get() = !(isAgent && !isDelegated && runId != null)

    fun has(scope: TokenScope) = scope in scopes

    companion object {
        val ALL = TokenScope.entries.toSet()

        /** Scopes of a delegated run token: the agent can read and write as the user, never administer. */
        val DELEGATED = setOf(TokenScope.READ, TokenScope.WRITE)

        /** Scopes of an integration: it only sends alerts. */
        val INTEGRATION = setOf(TokenScope.ALERTS_INGEST)
        val system = Principal(Actor.system, null, OrgRole.ADMIN, ALL)

        fun integration(client: String) = Principal(Actor.Integration(client), null, null, INTEGRATION)
    }
}
