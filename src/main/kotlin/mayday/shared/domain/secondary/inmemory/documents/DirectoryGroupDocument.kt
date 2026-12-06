package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.DirectoryGroup
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class DirectoryGroupDocument(
    val id: Id,
    val displayName: String,
    val externalId: String? = null,
    val createdAt: Ts,
    val updatedAt: Ts,
)

fun DirectoryGroup.toDocument() =
    DirectoryGroupDocument(
        id = id,
        displayName = displayName,
        externalId = externalId,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

fun DirectoryGroupDocument.toDomain() =
    DirectoryGroup(
        id = id,
        displayName = displayName,
        externalId = externalId,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
