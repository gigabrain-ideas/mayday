package mayday.organization.domain.model

/** The identity provider groups of a team: the people in [members] are its members, the people in [owners] its owners. */
data class TeamGroups(
    val members: Set<String> = emptySet(),
    val owners: Set<String> = emptySet(),
)

/** The team with exactly these [groups]. Blank names do not count. */
fun Team.linkedTo(groups: TeamGroups) = copy(memberGroups = clean(groups.members), ownerGroups = clean(groups.owners))

private fun clean(groups: Set<String>) = groups.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
