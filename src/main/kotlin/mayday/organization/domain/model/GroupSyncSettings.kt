package mayday.organization.domain.model

/**
 * [autoCreate]: a group that no team links to creates a team, when [filter] (a regular expression) matches its key or name.
 * [ownerSuffix]: a group named "<base><suffix>" becomes the owner group of the team of group "<base>".
 * [claim]: the dotted path of the groups claim in access tokens. Blank turns group sync at sign-in off.
 */
data class GroupSyncSettings(
    val autoCreate: Boolean = false,
    val filter: String = "",
    val ownerSuffix: String = "",
    val claim: String = "",
) {
    private val regex: Regex? = filter.trim().takeIf { it.isNotEmpty() }?.let { Regex(it) }

    fun matches(
        key: String,
        name: String?,
    ) = regex == null || regex.containsMatchIn(key) || (name != null && regex.containsMatchIn(name))
}
