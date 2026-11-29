package mayday.infrastructure.documents

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.DirectoryGroup
import mayday.infrastructure.json.Ts

@Serializable
data class DirectoryGroupDocument(
    val id: String,
    val displayName: String,
    val externalId: String? = null,
    val createdAt: Ts,
    val updatedAt: Ts,
)

fun DirectoryGroup.toDocument() = DirectoryGroupDocument(
    id = id, displayName = displayName, externalId = externalId, createdAt = createdAt, updatedAt = updatedAt,
)

fun DirectoryGroupDocument.toDomain() = DirectoryGroup(
    id = id, displayName = displayName, externalId = externalId, createdAt = createdAt, updatedAt = updatedAt,
)
