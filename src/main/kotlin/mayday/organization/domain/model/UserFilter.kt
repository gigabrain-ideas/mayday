package mayday.organization.domain.model

import java.util.UUID

/** The attributes that find a provisioned user. */
sealed interface UserFilter {
    data class ByEmail(
        val email: String,
    ) : UserFilter

    data class ByExternalId(
        val externalId: String,
    ) : UserFilter

    data class ById(
        val id: UUID,
    ) : UserFilter
}
