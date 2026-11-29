package mayday.identity.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

/** A group that a SCIM client provisioned. [key] links it to teams: the externalId (Entra: object id) or else the display name. */
@Serializable
data class DirectoryGroup(
    val id: String,
    val displayName: String,
    val externalId: String? = null,
    val createdAt: Ts,
    val updatedAt: Ts,
) {
    val key: String get() = externalId?.takeIf { it.isNotBlank() } ?: displayName
}
