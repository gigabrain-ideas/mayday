package mayday.organization.domain.model

/** User attributes that a SCIM client sets. */
data class ProvisionedUser(
    val userName: String,
    val name: String,
    val active: Boolean = true,
    val externalId: String? = null,
    val primaryEmail: String? = null,
) {
    /** The account email: a userName that is an email address wins over the primary email. */
    val email: String get() = if (userName.contains('@')) userName else primaryEmail ?: userName
}
