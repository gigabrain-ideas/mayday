package mayday.organization.domain.primary

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team

/** Projects and the teams in them. Teams own alerts, incidents, schedules and runbooks. */
interface Organization {
    suspend fun projects(): List<Project>

    suspend fun teams(): List<Team>

    /** By id or slug. */
    suspend fun project(id: String): Project

    /** By id or slug. */
    suspend fun team(id: String): Team

    suspend fun teamOrNull(id: String): Team?

    suspend fun teamsWithGroups(): List<Team>

    /** A free slug made from [name]: "payments", then "payments-2", "payments-3" and so on. */
    suspend fun freeSlug(name: String): String

    suspend fun createProject(
        name: String,
        slug: String?,
        description: String = "",
    ): Project

    suspend fun updateProject(
        id: String,
        name: String?,
        description: String?,
    ): Project

    suspend fun deleteProject(id: String)

    suspend fun createTeam(
        name: String,
        slug: String?,
        projectId: String?,
        description: String = "",
        memberGroups: Set<String> = emptySet(),
        ownerGroups: Set<String> = emptySet(),
    ): Team

    /** [projectId] null keeps the project, empty removes it. */
    suspend fun updateTeam(
        id: String,
        name: String?,
        projectId: String?,
        description: String?,
    ): Team

    suspend fun renameTeam(
        id: String,
        name: String,
    ): Team

    suspend fun setTeamGroups(
        id: String,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ): Team

    suspend fun deleteTeam(id: String)
}
