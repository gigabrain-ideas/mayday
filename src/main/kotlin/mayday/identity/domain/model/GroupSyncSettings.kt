package mayday.identity.domain.model

/**
 * [autoCreate]: a group that no team links to creates a team, when [filter] (a regular expression) matches its key or name.
 * [ownerSuffix]: a group named "<base><suffix>" becomes the owner group of the team of group "<base>".
 */
data class GroupSyncSettings(val autoCreate: Boolean = false, val filter: String = "", val ownerSuffix: String = "") {
    private val regex: Regex? = filter.trim().takeIf { it.isNotEmpty() }?.let { Regex(it) }
    fun matches(key: String, name: String?) = regex == null || regex.containsMatchIn(key) || (name != null && regex.containsMatchIn(name))
}
