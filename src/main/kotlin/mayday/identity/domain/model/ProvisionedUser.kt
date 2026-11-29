package mayday.identity.domain.model

import mayday.identity.domain.model.User

/** User attributes that a SCIM client sets. */
data class ProvisionedUser(
    val email: String,
    val name: String,
    val active: Boolean = true,
    val externalId: String? = null,
)
