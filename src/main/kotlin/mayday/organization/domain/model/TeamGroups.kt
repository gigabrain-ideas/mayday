package mayday.organization.domain.model

/** The identity provider groups of a team: the people in [members] are its members, the people in [owners] its owners. */
data class TeamGroups(
    val members: Set<String> = emptySet(),
    val owners: Set<String> = emptySet(),
)
