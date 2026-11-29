package mayday.identity.domain.model

import java.time.Instant

/** A token that lets an agent act for a person, optionally for one run. */
data class DelegationClaims(
    val userId: String,
    val agentId: String,
    val runId: String?,
    val scopes: Set<TokenScope>,
    val issuedAt: Instant,
    val expiresAt: Instant,
)
