package mayday.organization.domain.model

import java.time.Instant

/** A token that lets an agent act for a person during one run. [id] binds it to the run. */
data class Delegation(
    val id: String,
    val token: String,
    val expiresAt: Instant?,
) {
    override fun toString() = "Delegation(id=$id, expiresAt=$expiresAt)"
}
