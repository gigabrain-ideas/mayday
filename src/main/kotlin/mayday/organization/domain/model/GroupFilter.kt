package mayday.organization.domain.model

import java.util.UUID

/** The attributes that find a provisioned group. */
sealed interface GroupFilter {
    data class ByDisplayName(
        val displayName: String,
    ) : GroupFilter

    data class ByExternalId(
        val externalId: String,
    ) : GroupFilter

    data class ById(
        val id: UUID,
    ) : GroupFilter
}
