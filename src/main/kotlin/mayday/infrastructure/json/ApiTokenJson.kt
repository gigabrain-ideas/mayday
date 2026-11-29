package mayday.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.ApiToken
import mayday.identity.domain.model.OwnerKind
import mayday.identity.domain.model.TokenScope

@Serializable
data class ApiTokenJson(
    val id: String,
    val name: String,
    val ownerKind: OwnerKind,
    val ownerId: String,
    val prefix: String,
    val scopes: Set<TokenScope>,
    val createdAt: Ts,
    val expiresAt: Ts? = null,
)

fun ApiToken.toJson() = ApiTokenJson(
    id = id, name = name, ownerKind = ownerKind, ownerId = ownerId, prefix = prefix, scopes = scopes,
    createdAt = createdAt, expiresAt = expiresAt,
)
