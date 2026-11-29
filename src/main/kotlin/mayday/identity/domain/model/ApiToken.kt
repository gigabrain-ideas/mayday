package mayday.identity.domain.model

import java.time.Instant

data class ApiToken(
    val id: String,
    val name: String,
    val ownerKind: OwnerKind,
    val ownerId: String,
    val hash: String,
    val prefix: String,
    val scopes: Set<TokenScope>,
    val createdAt: Instant,
    val expiresAt: Instant? = null,
)
