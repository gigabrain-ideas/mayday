package mayday.infrastructure.documents

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.ApiToken
import mayday.identity.domain.model.OwnerKind
import mayday.identity.domain.model.TokenScope
import mayday.infrastructure.json.Ts

@Serializable
data class ApiTokenDocument(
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

fun ApiToken.toDocument() = ApiTokenDocument(
    id = id, name = name, ownerKind = ownerKind, ownerId = ownerId, hash = hash, prefix = prefix, scopes = scopes,
    createdAt = createdAt, expiresAt = expiresAt,
)

fun ApiTokenDocument.toDomain() = ApiToken(
    id = id, name = name, ownerKind = ownerKind, ownerId = ownerId, hash = hash, prefix = prefix, scopes = scopes,
    createdAt = createdAt, expiresAt = expiresAt,
)
