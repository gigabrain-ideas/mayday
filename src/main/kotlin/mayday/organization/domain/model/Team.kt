package mayday.organization.domain.model

import java.time.Instant
import java.util.UUID

data class Team(
    val id: UUID,
    /** The value of the `team` label that alerts for this team carry, for example "sre". */
    val alertLabel: String,
    val name: String,
    val projectId: UUID? = null,
    val description: String = "",
    val createdAt: Instant,
    /** Identity provider groups whose members are the team members. When set, the identity provider owns the membership. */
    val memberGroups: Set<String> = emptySet(),
    /** Identity provider groups whose members are the team owners. When set, the identity provider owns the owner role. */
    val ownerGroups: Set<String> = emptySet(),
) {
    val membershipManaged: Boolean get() = memberGroups.isNotEmpty()
    val ownersManaged: Boolean get() = ownerGroups.isNotEmpty()
    val groups: Set<String> get() = memberGroups + ownerGroups
}
