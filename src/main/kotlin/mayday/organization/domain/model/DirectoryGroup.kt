package mayday.organization.domain.model

import java.time.Instant
import java.util.UUID

/** A group that a SCIM client provisioned. [key] links it to teams: the externalId (Entra: object id) or else the display name. */
data class DirectoryGroup(
    val id: UUID,
    val displayName: String,
    val externalId: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val key: String get() = externalId?.takeIf { it.isNotBlank() } ?: displayName
}
