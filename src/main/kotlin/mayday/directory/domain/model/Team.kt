package mayday.directory.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class Team(
    val id: String,
    val slug: String,
    val name: String,
    val projectId: String? = null,
    val description: String = "",
    val createdAt: Ts,
    /** Identity provider groups whose members are the team members. When set, the identity provider owns the membership. */
    val memberGroups: Set<String> = emptySet(),
    /** Identity provider groups whose members are the team owners. When set, the identity provider owns the owner role. */
    val ownerGroups: Set<String> = emptySet(),
) {
    val membershipManaged: Boolean get() = memberGroups.isNotEmpty()
    val ownersManaged: Boolean get() = ownerGroups.isNotEmpty()
    val groups: Set<String> get() = memberGroups + ownerGroups
}
