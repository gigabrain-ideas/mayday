package mayday.identity.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class ApiToken(
    val id: String,
    val name: String,
    val ownerKind: OwnerKind,
    val ownerId: String,
    val hash: String,
    val prefix: String,
    val scopes: Set<TokenScope>,
    val createdAt: Ts,
    val expiresAt: Ts? = null,
)
