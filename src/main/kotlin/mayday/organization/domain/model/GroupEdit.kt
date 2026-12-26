package mayday.organization.domain.model

import java.util.UUID

/** One step in the change of a [DirectoryGroup]. The steps of a change apply in order, and either all of them apply or none. */
sealed interface GroupEdit {
    data class Rename(
        val displayName: String,
    ) : GroupEdit

    data class SetExternalId(
        val externalId: String?,
    ) : GroupEdit

    data class AddMembers(
        val ids: Set<UUID>,
    ) : GroupEdit

    data class RemoveMembers(
        val ids: Set<UUID>,
    ) : GroupEdit

    data class ReplaceMembers(
        val ids: Set<UUID>,
    ) : GroupEdit
}
