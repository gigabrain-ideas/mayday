package mayday.organization.domain.primary

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import java.util.UUID

/** Projects and the teams in them. Teams own alerts, incidents, schedules and runbooks. */
interface Organization {
    suspend fun projects(): List<Project>

    suspend fun teams(): List<Team>

    suspend fun project(id: UUID): Project

    suspend fun team(id: UUID): Team

    suspend fun teamOrNull(id: UUID): Team?

    /** The team whose alert label is [label]. Alert intake uses it to find the team of an alert. */
    suspend fun teamByAlertLabel(label: String): Team

    suspend fun teamsWithGroups(): List<Team>

    /** A free alert label made from [name]: "payments", then "payments-2", "payments-3" and so on. */
    suspend fun freeAlertLabel(name: String): String

    suspend fun createProject(
        name: String,
        description: String = "",
    ): Project

    suspend fun updateProject(
        id: UUID,
        name: String?,
        description: String?,
    ): Project

    suspend fun deleteProject(id: UUID)

    suspend fun createTeam(
        name: String,
        alertLabel: String?,
        projectId: UUID?,
        description: String = "",
        memberGroups: Set<String> = emptySet(),
        ownerGroups: Set<String> = emptySet(),
    ): Team

    /** [keepProject] keeps the project. Else [projectId] is the new project, and null removes it. */
    suspend fun updateTeam(
        id: UUID,
        name: String?,
        projectId: UUID?,
        description: String?,
        keepProject: Boolean = false,
    ): Team

    suspend fun renameTeam(
        id: UUID,
        name: String,
    ): Team

    suspend fun setTeamGroups(
        id: UUID,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ): Team

    suspend fun deleteTeam(id: UUID)
}
