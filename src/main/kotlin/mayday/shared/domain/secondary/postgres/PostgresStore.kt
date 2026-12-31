package mayday.shared.domain.secondary.postgres

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.ClientAuth
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.McpServerConfig
import mayday.agents.domain.model.OAuthGrant
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.TriggerEvent
import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.LlmConfigRepository
import mayday.agents.domain.secondary.McpServerRepository
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertPosition
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.secondary.AlertDefinitionRepository
import mayday.alerting.domain.secondary.AlertRepository
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.model.ActionItem
import mayday.incidents.domain.model.AlertCount
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.PostmortemStatus
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.incidents.domain.secondary.ReportSource
import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPage
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.model.UnpagedAlert
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.secondary.ChangeRequestRepository
import mayday.policy.domain.secondary.SettingRepository
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookApproval
import mayday.runbooks.domain.model.RunbookStatus
import mayday.runbooks.domain.secondary.RunbookRepository
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.IncidentKey
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.AdapterStore
import org.ktorm.database.Database
import org.ktorm.dsl.AssignmentsBuilder
import org.ktorm.dsl.QueryRowSet
import org.ktorm.dsl.and
import org.ktorm.dsl.asc
import org.ktorm.dsl.associate
import org.ktorm.dsl.batchInsert
import org.ktorm.dsl.cast
import org.ktorm.dsl.count
import org.ktorm.dsl.delete
import org.ktorm.dsl.deleteAll
import org.ktorm.dsl.desc
import org.ktorm.dsl.eq
import org.ktorm.dsl.from
import org.ktorm.dsl.greater
import org.ktorm.dsl.greaterEq
import org.ktorm.dsl.groupBy
import org.ktorm.dsl.inList
import org.ktorm.dsl.innerJoin
import org.ktorm.dsl.insert
import org.ktorm.dsl.isNotNull
import org.ktorm.dsl.isNull
import org.ktorm.dsl.leftJoin
import org.ktorm.dsl.less
import org.ktorm.dsl.lessEq
import org.ktorm.dsl.like
import org.ktorm.dsl.limit
import org.ktorm.dsl.map
import org.ktorm.dsl.or
import org.ktorm.dsl.orderBy
import org.ktorm.dsl.plus
import org.ktorm.dsl.select
import org.ktorm.dsl.selectDistinct
import org.ktorm.dsl.update
import org.ktorm.dsl.where
import org.ktorm.dsl.whereWithConditions
import org.ktorm.schema.BaseTable
import org.ktorm.schema.Column
import org.ktorm.schema.ColumnDeclaring
import org.ktorm.schema.LocalDateSqlType
import org.ktorm.support.postgresql.LockingMode
import org.ktorm.support.postgresql.LockingWait
import org.ktorm.support.postgresql.PostgreSqlDialect
import org.ktorm.support.postgresql.ilike
import org.ktorm.support.postgresql.insertOrUpdate
import org.ktorm.support.postgresql.locking
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import javax.sql.DataSource

/**
 * Flyway owns the schema (`db/migration`); the store expects it migrated. Each repository maps rows to domain objects.
 * [reports] is a small separate pool for report queries, so many open report pages cannot take the connections of list and detail pages.
 */
class PostgresStore(
    dataSource: DataSource,
    reports: DataSource = dataSource,
) : AdapterStore {
    private val db = Database.connect(dataSource, PostgreSqlDialect())
    private val reportDb = Database.connect(reports, PostgreSqlDialect())

    private companion object {
        const val EXISTS = "It exists already."
        const val MISSING = "It refers to a record that does not exist."
        const val IN_USE = "It is in use. The audit trail keeps its references."
        const val SCAN_BATCH = 500
        val LIKE_SYNTAX = Regex("""[\\%_]""")
        val translator = SQLErrorCodeSQLExceptionTranslator("PostgreSQL")
        val ACTIVE_RUNS = RunStatus.entries.filter { it.active }.map { it.name }
    }

    // ---- helpers ----

    private suspend fun <T> io(
        database: Database = db,
        unique: String = EXISTS,
        foreign: String = MISSING,
        block: Database.() -> T,
    ): T =
        withContext(Dispatchers.IO) {
            try {
                database.block()
            } catch (e: Exception) {
                val sql =
                    generateSequence<Throwable>(e) { it.cause }.filterIsInstance<SQLException>().firstOrNull()
                        ?: throw e
                throw when {
                    sql.sqlState == "23505" -> Conflict(unique)
                    sql.sqlState == "23503" || sql.sqlState == "23001" -> Conflict(foreign)
                    transient(sql) -> Unavailable("The database is busy. Try again.")
                    else -> e
                }
            }
        }

    private fun transient(e: SQLException) =
        when (translator.translate("store", null, e)) {
            is TransientDataAccessException, is RecoverableDataAccessException, is DataAccessResourceFailureException -> true
            else -> false
        }

    private fun <T : BaseTable<*>> Database.upsert(
        table: T,
        vararg keys: Column<*>,
        values: AssignmentsBuilder.() -> Unit,
    ) = insertOrUpdate(table) {
        values()
        onConflict(*keys) { values() }
    }

    private fun Database.actors(ids: Iterable<UUID?>): Map<UUID, Actor> {
        val known = ids.filterNotNull().toSet()
        if (known.isEmpty()) return emptyMap()
        return from(ActorsT)
            .leftJoin(UsersT, on = UsersT.id eq ActorsT.userId)
            .leftJoin(AgentsT, on = AgentsT.id eq ActorsT.agentId)
            .select(ActorsT.columns + UsersT.name + AgentsT.name)
            .where { ActorsT.id inList known }
            .associate { it[ActorsT.id]!! to it.actor() }
    }

    private fun QueryRowSet.actor() =
        when (ActorKind.valueOf(this[ActorsT.kind]!!)) {
            ActorKind.USER -> Actor.User(this[ActorsT.userId]!!, this[UsersT.name]!!)
            ActorKind.AGENT -> Actor.Agent(this[ActorsT.agentId]!!, this[AgentsT.name]!!, this[ActorsT.onBehalfOf])
            ActorKind.SYSTEM -> Actor.System(this[ActorsT.ref]!!, this[ActorsT.name]!!)
            ActorKind.INTEGRATION -> Actor.Integration(this[ActorsT.ref]!!, this[ActorsT.name]!!)
        }

    private fun Database.versioned(
        table: BaseTable<*>,
        id: Column<UUID>,
        version: Column<Long>,
        key: UUID,
        expected: Long?,
        changed: String,
        values: AssignmentsBuilder.() -> Unit,
    ) {
        if (expected == null) {
            insert(table) { values() }
        } else {
            val n =
                update(table) {
                    values()
                    where { (id eq key) and (version eq expected) }
                }
            if (n == 0) throw Conflict(changed)
        }
    }

    /** The LIKE pattern of a value that contains the trimmed text as it is. Null when it is blank. */
    private fun containing(text: String?) =
        text?.trim()?.takeIf { it.isNotEmpty() }?.let { "%${LIKE_SYNTAX.replace(it) { c -> "\\${c.value}" }}%" }

    private fun <T> List<T>.page(
        limit: Int,
        cursor: (T) -> String,
    ) = if (size >
        limit
    ) {
        Page(take(limit), cursor(this[limit - 1]))
    } else {
        Page(this)
    }

    // ---- directory ----

    private fun QueryRowSet.project() =
        Project(
            this[ProjectsT.id]!!,
            this[ProjectsT.name]!!,
            this[ProjectsT.description]!!,
            this[ProjectsT.createdAt]!!,
        )

    override val projects =
        object : ProjectRepository {
            override suspend fun get(id: UUID) =
                io {
                    from(ProjectsT)
                        .select()
                        .where { ProjectsT.id eq id }
                        .map { it.project() }
                        .firstOrNull()
                }

            override suspend fun list() =
                io { from(ProjectsT).select().orderBy(ProjectsT.createdAt.asc(), ProjectsT.id.asc()).map { it.project() } }

            override suspend fun save(project: Project) {
                io {
                    upsert(ProjectsT, ProjectsT.id) {
                        set(ProjectsT.id, project.id)
                        set(ProjectsT.name, project.name)
                        set(ProjectsT.description, project.description)
                        set(ProjectsT.createdAt, project.createdAt)
                    }
                }
            }

            override suspend fun delete(id: UUID) {
                io(foreign = IN_USE) { delete(ProjectsT) { it.id eq id } }
            }
        }

    private fun Database.teams(where: () -> ColumnDeclaring<Boolean>): List<Team> {
        val rows =
            from(TeamsT)
                .select()
                .where(where)
                .orderBy(TeamsT.createdAt.asc(), TeamsT.id.asc())
                .rows(TeamsT.columns)
        if (rows.isEmpty()) return emptyList()
        val groups =
            from(TeamGroupsT)
                .select()
                .where { TeamGroupsT.teamId inList rows.map { it[TeamsT.id]!! } }
                .map { Triple(it[TeamGroupsT.teamId]!!, it[TeamGroupsT.role]!!, it[TeamGroupsT.groupKey]!!) }
                .groupBy { it.first }
        return rows.map { r ->
            val id = r[TeamsT.id]!!
            val g = groups[id].orEmpty()
            Team(
                id,
                r[TeamsT.alertLabel]!!,
                r[TeamsT.name]!!,
                r[TeamsT.projectId],
                r[TeamsT.description]!!,
                r[TeamsT.createdAt]!!,
                g.filter { it.second == "MEMBER" }.map { it.third }.toSet(),
                g.filter { it.second == "OWNER" }.map { it.third }.toSet(),
            )
        }
    }

    override val teams =
        object : TeamRepository {
            override suspend fun get(id: UUID) = io { teams { TeamsT.id eq id }.firstOrNull() }

            override suspend fun byAlertLabel(label: String) = io { teams { TeamsT.alertLabel eq label }.firstOrNull() }

            override suspend fun list() = io { teams { TeamsT.id.isNotNull() } }

            override suspend fun save(team: Team) {
                io(unique = "Another team has this alert label.") {
                    useTransaction {
                        upsert(TeamsT, TeamsT.id) {
                            set(TeamsT.id, team.id)
                            set(TeamsT.alertLabel, team.alertLabel)
                            set(TeamsT.name, team.name)
                            set(TeamsT.projectId, team.projectId)
                            set(TeamsT.description, team.description)
                            set(TeamsT.createdAt, team.createdAt)
                        }
                        delete(TeamGroupsT) { it.teamId eq team.id }
                        val groups = team.memberGroups.map { "MEMBER" to it } + team.ownerGroups.map { "OWNER" to it }
                        if (groups.isNotEmpty()) {
                            batchInsert(TeamGroupsT) {
                                groups.forEach { (role, key) ->
                                    item {
                                        set(TeamGroupsT.teamId, team.id)
                                        set(TeamGroupsT.role, role)
                                        set(TeamGroupsT.groupKey, key)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            override suspend fun delete(id: UUID) {
                io(foreign = IN_USE) { delete(TeamsT) { it.id eq id } }
            }
        }

    // ---- identity ----

    private fun Database.users(
        where: () -> ColumnDeclaring<Boolean>,
        limit: Int? = null,
    ): List<User> {
        val q = from(UsersT).select().where(where).orderBy(UsersT.email.asc())
        val rows = (if (limit != null) q.limit(limit) else q).rows(UsersT.columns)
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[UsersT.id]!! }
        val teams =
            from(UserTeamsT)
                .select()
                .where { UserTeamsT.userId inList keys }
                .map {
                    Triple(
                        it[UserTeamsT.userId]!!,
                        it[UserTeamsT.teamId]!!,
                        TeamRole.valueOf(it[UserTeamsT.role]!!),
                    )
                }.groupBy { it.first }
        val admins =
            from(UserProjectAdminsT)
                .select()
                .where { UserProjectAdminsT.userId inList keys }
                .map { it[UserProjectAdminsT.userId]!! to it[UserProjectAdminsT.projectId]!! }
                .groupBy({ it.first }, { it.second })
        val groups =
            from(UserGroupsT)
                .select()
                .where { UserGroupsT.userId inList keys }
                .map { Triple(it[UserGroupsT.userId]!!, it[UserGroupsT.source]!!, it[UserGroupsT.groupKey]!!) }
                .groupBy { it.first }
        return rows.map { r ->
            val id = r[UsersT.id]!!
            val g = groups[id].orEmpty()
            User(
                id,
                r[UsersT.email]!!,
                r[UsersT.name]!!,
                OrgRole.valueOf(r[UsersT.orgRole]!!),
                teams[id].orEmpty().associate {
                    it.second to
                        it.third
                },
                admins[id].orEmpty().toSet(),
                r[UsersT.externalId],
                r[UsersT.disabled]!!,
                r[UsersT.createdAt]!!,
                r[UsersT.allowAgentAdmin]!!,
                g
                    .filter {
                        it.second == "IDP"
                    }.map { it.third }
                    .toSet(),
                g.filter { it.second == "SCIM" }.map { it.third }.toSet(),
                r[UsersT.scimExternalId],
            )
        }
    }

    override val users: UserRepository = Users()

    /** Open, so the Spring cache can proxy it. */
    open inner class Users : UserRepository {
        override suspend fun get(id: UUID) = io { users({ UsersT.id eq id }).firstOrNull() }

        override suspend fun byEmail(email: String) = io { users({ UsersT.email eq email.lowercase() }).firstOrNull() }

        override suspend fun byExternalId(externalId: String) = io { users({ UsersT.externalId eq externalId }).firstOrNull() }

        override suspend fun count() = io { from(UsersT).select(count(UsersT.id)).map { it.getLong(1) }.first() }

        override suspend fun withAgentAdmin() = io { users({ UsersT.allowAgentAdmin eq true }) }

        override suspend fun byTeam(teamId: UUID) =
            io {
                users({
                    UsersT.id inList from(UserTeamsT).select(UserTeamsT.userId).where { UserTeamsT.teamId eq teamId }
                })
            }

        override suspend fun byIds(ids: Collection<UUID>) =
            ids.toSet().let { valid ->
                if (valid.isEmpty()) {
                    emptyList()
                } else {
                    io {
                        users({
                            UsersT.id inList
                                valid
                        })
                    }
                }
            }

        override suspend fun withGroups(keys: Set<String>) =
            if (keys.isEmpty()) {
                emptyList()
            } else {
                io {
                    users(
                        {
                            UsersT.id inList
                                from(
                                    UserGroupsT,
                                ).selectDistinct(UserGroupsT.userId).where { UserGroupsT.groupKey inList keys }
                        },
                    )
                }
            }

        override suspend fun byScimExternalId(externalId: String) = io { users({ UsersT.scimExternalId eq externalId }).firstOrNull() }

        override suspend fun list(
            query: String?,
            cursor: String?,
            limit: Int,
        ): Page<User> {
            val q = containing(query)
            return io {
                users({
                    listOfNotNull<ColumnDeclaring<Boolean>>(
                        cursor?.let { UsersT.email greater it },
                        q?.let {
                            (UsersT.email ilike it) or
                                (UsersT.name ilike it)
                        },
                    ).reduceOrNull { a, b -> a and b } ?: UsersT.id.isNotNull()
                }, limit + 1)
            }.page(limit) { it.email }
        }

        override suspend fun save(user: User) {
            io(unique = "A user with this email or external ID exists") {
                useTransaction {
                    upsert(UsersT, UsersT.id) {
                        set(UsersT.id, user.id)
                        set(UsersT.email, user.email)
                        set(UsersT.name, user.name)
                        set(UsersT.orgRole, user.orgRole.name)
                        set(UsersT.externalId, user.externalId)
                        set(UsersT.disabled, user.disabled)
                        set(UsersT.createdAt, user.createdAt)
                        set(UsersT.allowAgentAdmin, user.allowAgentAdmin)
                        set(UsersT.scimExternalId, user.scimExternalId)
                    }
                    delete(UserTeamsT) { it.userId eq user.id }
                    if (user.teams.isNotEmpty()) {
                        batchInsert(UserTeamsT) {
                            user.teams.forEach { (team, role) ->
                                item {
                                    set(UserTeamsT.userId, user.id)
                                    set(UserTeamsT.teamId, team)
                                    set(UserTeamsT.role, role.name)
                                }
                            }
                        }
                    }
                    delete(UserProjectAdminsT) { it.userId eq user.id }
                    if (user.projectAdmin.isNotEmpty()) {
                        batchInsert(UserProjectAdminsT) {
                            user.projectAdmin.forEach { p ->
                                item {
                                    set(UserProjectAdminsT.userId, user.id)
                                    set(UserProjectAdminsT.projectId, p)
                                }
                            }
                        }
                    }
                    delete(UserGroupsT) { it.userId eq user.id }
                    val groups = user.idpGroups.map { "IDP" to it } + user.scimGroups.map { "SCIM" to it }
                    if (groups.isNotEmpty()) {
                        batchInsert(UserGroupsT) {
                            groups.forEach { (source, key) ->
                                item {
                                    set(UserGroupsT.userId, user.id)
                                    set(UserGroupsT.source, source)
                                    set(UserGroupsT.groupKey, key)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun QueryRowSet.group() =
        DirectoryGroup(
            this[DirectoryGroupsT.id]!!,
            this[DirectoryGroupsT.displayName]!!,
            this[DirectoryGroupsT.externalId],
            this[DirectoryGroupsT.createdAt]!!,
            this[DirectoryGroupsT.updatedAt]!!,
        )

    override val groups =
        object : GroupRepository {
            override suspend fun get(id: UUID) =
                io {
                    from(DirectoryGroupsT)
                        .select()
                        .where {
                            DirectoryGroupsT.id eq
                                id
                        }.map { it.group() }
                        .firstOrNull()
                }

            override suspend fun list() =
                io { from(DirectoryGroupsT).select().orderBy(DirectoryGroupsT.createdAt.asc()).map { it.group() } }

            override suspend fun save(group: DirectoryGroup) {
                io {
                    upsert(DirectoryGroupsT, DirectoryGroupsT.id) {
                        set(DirectoryGroupsT.id, group.id)
                        set(DirectoryGroupsT.displayName, group.displayName)
                        set(DirectoryGroupsT.externalId, group.externalId)
                        set(DirectoryGroupsT.createdAt, group.createdAt)
                        set(DirectoryGroupsT.updatedAt, group.updatedAt)
                    }
                }
            }

            override suspend fun delete(id: UUID) {
                io { delete(DirectoryGroupsT) { it.id eq id } }
            }
        }

    // ---- policy ----

    private fun scopeId(
        scope: Scope,
        project: UUID?,
        team: UUID?,
    ) = when (scope) {
        Scope.ORG -> null
        Scope.PROJECT -> project!!
        Scope.TEAM -> team!!
    }

    override val settings =
        object : SettingRepository {
            override suspend fun all() =
                io {
                    val rows = from(SettingsT).select().rows(SettingsT.columns)
                    val actors = actors(rows.map { it[SettingsT.updatedBy] })
                    rows.map { r ->
                        val scope = Scope.valueOf(r[SettingsT.scope]!!)
                        SettingValue(
                            scope,
                            scopeId(scope, r[SettingsT.projectId], r[SettingsT.teamId]),
                            r[SettingsT.key]!!,
                            r[SettingsT.value]!!,
                            Enforcement.valueOf(r[SettingsT.enforcement]!!),
                            r[SettingsT.exception]!!,
                            actors.getValue(r[SettingsT.updatedBy]!!),
                            r[SettingsT.updatedAt]!!,
                        )
                    }
                }

            override suspend fun save(value: SettingValue) {
                io {
                    upsert(SettingsT, SettingsT.scope, SettingsT.projectId, SettingsT.teamId, SettingsT.key) {
                        set(SettingsT.scope, value.scope.name)
                        set(SettingsT.projectId, value.scopeId.takeIf { value.scope == Scope.PROJECT })
                        set(SettingsT.teamId, value.scopeId.takeIf { value.scope == Scope.TEAM })
                        set(SettingsT.key, value.key)
                        set(SettingsT.value, value.value)
                        set(SettingsT.enforcement, value.enforcement.name)
                        set(SettingsT.exception, value.exception)
                        set(SettingsT.updatedBy, value.updatedBy)
                        set(SettingsT.updatedAt, value.updatedAt)
                    }
                }
            }

            override suspend fun delete(value: SettingValue) {
                val scopeId = value.scopeId
                io {
                    delete(SettingsT) {
                        val owner =
                            when {
                                scopeId == null -> it.projectId.isNull() and it.teamId.isNull()
                                value.scope == Scope.PROJECT -> it.projectId eq scopeId
                                else -> it.teamId eq scopeId
                            }
                        (it.scope eq value.scope.name) and owner and (it.key eq value.key)
                    }
                }
            }
        }

    override val changeRequests =
        object : ChangeRequestRepository {
            private fun Database.load(where: () -> ColumnDeclaring<Boolean>): List<ChangeRequest> {
                val rows =
                    from(ChangeRequestsT)
                        .select()
                        .where(where)
                        .orderBy(ChangeRequestsT.createdAt.asc(), ChangeRequestsT.id.asc())
                        .rows(ChangeRequestsT.columns)
                val actors =
                    actors(
                        rows.flatMap {
                            listOf(
                                it[ChangeRequestsT.requestedBy],
                                it[ChangeRequestsT.decidedBy],
                            )
                        },
                    )
                return rows.map { r ->
                    val scope = Scope.valueOf(r[ChangeRequestsT.scope]!!)
                    ChangeRequest(
                        r[ChangeRequestsT.id]!!,
                        scope,
                        scopeId(scope, r[ChangeRequestsT.projectId], r[ChangeRequestsT.teamId]),
                        r[ChangeRequestsT.key]!!,
                        r[ChangeRequestsT.proposedValue]!!,
                        r[ChangeRequestsT.reason]!!,
                        ChangeRequestStatus.valueOf(r[ChangeRequestsT.status]!!),
                        actors.getValue(r[ChangeRequestsT.requestedBy]!!),
                        r[ChangeRequestsT.createdAt]!!,
                        r[ChangeRequestsT.decidedBy]?.let(actors::getValue),
                        r[ChangeRequestsT.decidedAt],
                        r[ChangeRequestsT.decisionNote]!!,
                    )
                }
            }

            override suspend fun get(id: UUID) = io { load { ChangeRequestsT.id eq id }.firstOrNull() }

            override suspend fun list(status: ChangeRequestStatus?) =
                io {
                    load {
                        if (status ==
                            null
                        ) {
                            ChangeRequestsT.id.isNotNull()
                        } else {
                            ChangeRequestsT.status eq status.name
                        }
                    }
                }

            override suspend fun save(request: ChangeRequest) {
                io {
                    upsert(ChangeRequestsT, ChangeRequestsT.id) {
                        set(ChangeRequestsT.id, request.id)
                        set(ChangeRequestsT.scope, request.scope.name)
                        set(ChangeRequestsT.projectId, request.scopeId.takeIf { request.scope == Scope.PROJECT })
                        set(ChangeRequestsT.teamId, request.scopeId.takeIf { request.scope == Scope.TEAM })
                        set(ChangeRequestsT.key, request.key)
                        set(ChangeRequestsT.proposedValue, request.proposedValue)
                        set(ChangeRequestsT.reason, request.reason)
                        set(ChangeRequestsT.status, request.status.name)
                        set(ChangeRequestsT.requestedBy, request.requestedBy)
                        set(ChangeRequestsT.createdAt, request.createdAt)
                        set(ChangeRequestsT.decidedBy, request.decidedBy)
                        set(ChangeRequestsT.decidedAt, request.decidedAt)
                        set(ChangeRequestsT.decisionNote, request.decisionNote)
                    }
                }
            }
        }

    // ---- incidents ----

    private fun Database.incidents(rows: List<Row>): List<Incident> {
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[IncidentsT.id]!! }
        val teams =
            from(IncidentTeamsT)
                .select()
                .where { IncidentTeamsT.incidentId inList keys }
                .orderBy(IncidentTeamsT.ordinal.asc())
                .map { it[IncidentTeamsT.incidentId]!! to it[IncidentTeamsT.teamId]!! }
                .groupBy({ it.first }, { it.second })
        val labels =
            from(IncidentLabelsT)
                .select()
                .where { IncidentLabelsT.incidentId inList keys }
                .map { it[IncidentLabelsT.incidentId]!! to (it[IncidentLabelsT.key]!! to it[IncidentLabelsT.value]!!) }
                .groupBy(
                    { it.first },
                    { it.second },
                )
        val alerts =
            from(AlertsT)
                .select(AlertsT.incidentId, AlertsT.id)
                .where { AlertsT.incidentId inList keys }
                .orderBy(AlertsT.firstSeenAt.asc(), AlertsT.id.asc())
                .map {
                    it[AlertsT.incidentId]!! to it[AlertsT.id]!!
                }.groupBy({ it.first }, { it.second })
        val pms =
            from(PostmortemsT)
                .select()
                .where {
                    PostmortemsT.incidentId inList keys
                }.rows(PostmortemsT.columns)
                .associateBy { it[PostmortemsT.incidentId]!! }
        val items =
            from(ActionItemsT)
                .select()
                .where { ActionItemsT.incidentId inList keys }
                .orderBy(ActionItemsT.ordinal.asc())
                .map {
                    it[ActionItemsT.incidentId]!! to
                        ActionItem(
                            it[ActionItemsT.text]!!,
                            it[ActionItemsT.owner]!!,
                            it[ActionItemsT.done]!!,
                        )
                }.groupBy({ it.first }, { it.second })
        val actors =
            actors(rows.map { it[IncidentsT.createdBy] } + pms.values.map { it[PostmortemsT.updatedBy] })
        return rows.map { r ->
            val id = r[IncidentsT.id]!!
            val number = r[IncidentsT.number]!!
            Incident(
                id = id,
                number = number,
                key = IncidentKey(r[IncidentsT.keyPrefix]!!, number).toString(),
                title = r[IncidentsT.title]!!,
                description = r[IncidentsT.description]!!,
                severity = Severity.valueOf(r[IncidentsT.severity]!!),
                status = IncidentStatus.valueOf(r[IncidentsT.status]!!),
                teamIds = teams[id].orEmpty(),
                commanderId = r[IncidentsT.commanderId],
                impactStartedAt = r[IncidentsT.impactStartedAt],
                impactEndedAt = r[IncidentsT.impactEndedAt],
                discoveredAt = r[IncidentsT.discoveredAt],
                reportedAt = r[IncidentsT.reportedAt]!!,
                acknowledgedAt = r[IncidentsT.acknowledgedAt],
                resolvedAt = r[IncidentsT.resolvedAt],
                postmortemRequired = r[IncidentsT.postmortemRequired]!!,
                postmortemDueAt = r[IncidentsT.postmortemDueAt],
                postmortem =
                    pms[id]?.let { p ->
                        Postmortem(
                            PostmortemStatus.valueOf(p[PostmortemsT.status]!!),
                            p[PostmortemsT.summary]!!,
                            p[PostmortemsT.impact]!!,
                            p[PostmortemsT.rootCause]!!,
                            p[PostmortemsT.detection]!!,
                            p[PostmortemsT.resolution]!!,
                            p[PostmortemsT.lessons]!!,
                            items[id].orEmpty(),
                            p[PostmortemsT.updatedBy]?.let(actors::getValue),
                            p[PostmortemsT.updatedAt],
                        )
                    },
                resolutionNotes = r[IncidentsT.resolutionNotes]!!,
                alertIds = alerts[id].orEmpty(),
                labels = labels[id].orEmpty().toMap(),
                createdBy = actors.getValue(r[IncidentsT.createdBy]!!),
                createdAt = r[IncidentsT.createdAt]!!,
                updatedAt = r[IncidentsT.updatedAt]!!,
                version = r[IncidentsT.version]!!,
            )
        }
    }

    /** Null when nothing can match: a filter on teams that are not stored. */
    private fun Database.incidentConditions(f: IncidentFilter): List<ColumnDeclaring<Boolean>>? {
        val c = mutableListOf<ColumnDeclaring<Boolean>>()
        if (f.statuses.isNotEmpty()) c += IncidentsT.status inList f.statuses.map { it.name }
        if (f.severities.isNotEmpty()) c += IncidentsT.severity inList f.severities.map { it.name }
        if (f.teamIds.isNotEmpty()) {
            val teams = f.teamIds.toSet().ifEmpty { return null }
            c +=
                IncidentsT.id inList
                from(IncidentTeamsT)
                    .selectDistinct(IncidentTeamsT.incidentId)
                    .where { IncidentTeamsT.teamId inList teams }
        }
        f.from?.let { c += IncidentsT.reportedAt greaterEq it }
        f.to?.let { c += IncidentsT.reportedAt less it }
        containing(f.query)?.let { c += IncidentsT.search like it.lowercase() }
        return c
    }

    private fun Database.incidentPage(
        f: IncidentFilter,
        before: Long?,
        limit: Int,
    ): List<Incident> {
        val c = incidentConditions(f) ?: return emptyList()
        val all = c + listOfNotNull(before?.let { IncidentsT.number less it })
        return incidents(
            from(IncidentsT)
                .select()
                .whereWithConditions {
                    it += all
                }.orderBy(IncidentsT.number.desc())
                .limit(limit)
                .rows(IncidentsT.columns),
        )
    }

    private val incidentRows = Incidents()
    override val incidents: IncidentRepository = incidentRows

    /** Open, so the Spring cache can proxy it. The alert ids of an incident are the alerts that point to it. */
    open inner class Incidents : IncidentRepository {
        override suspend fun nextNumber() =
            io {
                useConnection { c ->
                    c.prepareStatement("select nextval('incident_number')").use { s ->
                        s.executeQuery().use {
                            it.next()
                            it.getLong(1)
                        }
                    }
                }
            }

        override suspend fun get(id: UUID) =
            io {
                incidents(
                    from(IncidentsT)
                        .select()
                        .where {
                            IncidentsT.id eq
                                id
                        }.rows(IncidentsT.columns),
                ).firstOrNull()
            }

        override suspend fun byNumber(number: Long) =
            io {
                incidents(
                    from(IncidentsT)
                        .select()
                        .where { IncidentsT.number eq number }
                        .rows(IncidentsT.columns),
                ).firstOrNull()
            }

        override suspend fun save(
            incident: Incident,
            expectedVersion: Long?,
        ) = io(unique = "Incident exists") { useTransaction { write(incident, expectedVersion) } }

        override suspend fun saveOpenedBy(
            alertId: UUID,
            incident: Incident,
        ) = io(unique = "Incident exists") {
            useTransaction {
                write(incident, null)
                val linked =
                    update(AlertsT) {
                        set(AlertsT.incidentId, incident.id)
                        set(AlertsT.version, AlertsT.version + 1L)
                        where { (AlertsT.id eq alertId) and AlertsT.incidentId.isNull() }
                    }
                if (linked == 0) throw Conflict("The alert already has an incident")
            }
        }

        private fun Database.write(
            i: Incident,
            expectedVersion: Long?,
        ) {
            val key =
                IncidentKey.parse(i.key)?.takeIf { it.number == i.number }
                    ?: throw Invalid("The incident key must be the prefix and the number")
            versioned(
                IncidentsT,
                IncidentsT.id,
                IncidentsT.version,
                i.id,
                expectedVersion,
                "The incident changed. Reload and try again.",
            ) {
                set(IncidentsT.id, i.id)
                set(IncidentsT.keyPrefix, key.prefix)
                set(IncidentsT.number, i.number)
                set(IncidentsT.title, i.title)
                set(IncidentsT.description, i.description)
                set(IncidentsT.severity, i.severity.name)
                set(IncidentsT.status, i.status.name)
                set(IncidentsT.commanderId, i.commanderId)
                set(IncidentsT.impactStartedAt, i.impactStartedAt)
                set(IncidentsT.impactEndedAt, i.impactEndedAt)
                set(IncidentsT.discoveredAt, i.discoveredAt)
                set(IncidentsT.reportedAt, i.reportedAt)
                set(IncidentsT.acknowledgedAt, i.acknowledgedAt)
                set(IncidentsT.resolvedAt, i.resolvedAt)
                set(IncidentsT.postmortemRequired, i.postmortemRequired)
                set(IncidentsT.postmortemDueAt, i.postmortemDueAt)
                set(IncidentsT.resolutionNotes, i.resolutionNotes)
                set(IncidentsT.createdBy, i.createdBy)
                set(IncidentsT.createdAt, i.createdAt)
                set(IncidentsT.updatedAt, i.updatedAt)
                set(IncidentsT.version, i.version)
            }
            delete(IncidentTeamsT) { it.incidentId eq i.id }
            batchInsert(IncidentTeamsT) {
                i.teamIds.distinct().forEachIndexed {
                    n,
                    t,
                    ->
                    item {
                        set(IncidentTeamsT.incidentId, i.id)
                        set(IncidentTeamsT.teamId, t)
                        set(IncidentTeamsT.ordinal, n)
                    }
                }
            }
            delete(IncidentLabelsT) { it.incidentId eq i.id }
            if (i.labels.isNotEmpty()) {
                batchInsert(IncidentLabelsT) {
                    i.labels.forEach { (k, v) ->
                        item {
                            set(IncidentLabelsT.incidentId, i.id)
                            set(IncidentLabelsT.key, k)
                            set(IncidentLabelsT.value, v)
                        }
                    }
                }
            }
            delete(ActionItemsT) { it.incidentId eq i.id }
            val pm = i.postmortem
            if (pm == null) {
                delete(PostmortemsT) { it.incidentId eq i.id }
            } else {
                upsert(PostmortemsT, PostmortemsT.incidentId) {
                    set(PostmortemsT.incidentId, i.id)
                    set(PostmortemsT.status, pm.status.name)
                    set(PostmortemsT.summary, pm.summary)
                    set(PostmortemsT.impact, pm.impact)
                    set(PostmortemsT.rootCause, pm.rootCause)
                    set(PostmortemsT.detection, pm.detection)
                    set(PostmortemsT.resolution, pm.resolution)
                    set(PostmortemsT.lessons, pm.lessons)
                    set(PostmortemsT.updatedBy, pm.updatedBy)
                    set(PostmortemsT.updatedAt, pm.updatedAt)
                }
                if (pm.actionItems.isNotEmpty()) {
                    batchInsert(ActionItemsT) {
                        pm.actionItems.forEachIndexed { n, a ->
                            item {
                                set(ActionItemsT.incidentId, i.id)
                                set(ActionItemsT.ordinal, n)
                                set(ActionItemsT.text, a.text)
                                set(ActionItemsT.owner, a.owner)
                                set(ActionItemsT.done, a.done)
                            }
                        }
                    }
                }
            }
        }

        override suspend fun list(
            filter: IncidentFilter,
            cursor: String?,
            limit: Int,
        ): Page<Incident> = io { incidentPage(filter, cursor?.toLongOrNull(), limit + 1) }.page(limit) { it.number.toString() }

        /** Reads in batches on the report pool, so a long report holds no large result in memory. */
        suspend fun scan(
            filter: IncidentFilter,
            consumer: (Incident) -> Unit,
        ) {
            var before: Long? = null
            do {
                val batch = io(reportDb) { incidentPage(filter, before, SCAN_BATCH) }
                batch.forEach(consumer)
                before = batch.lastOrNull()?.number
            } while (batch.size == SCAN_BATCH)
        }
    }

    override val activity =
        object : ActivityRepository {
            override suspend fun append(entry: ActivityEntry) {
                io {
                    useTransaction {
                        insert(ActivityT) {
                            set(ActivityT.id, entry.id)
                            set(ActivityT.subjectType, entry.subject.type.name)
                            set(ActivityT.subjectId, entry.subject.id)
                            set(ActivityT.at, entry.at)
                            set(ActivityT.kind, entry.kind.name)
                            set(ActivityT.actor, entry.actor)
                            set(ActivityT.text, entry.text)
                        }
                        if (entry.data.isNotEmpty()) {
                            batchInsert(ActivityDataT) {
                                entry.data.forEach { (k, v) ->
                                    item {
                                        set(ActivityDataT.entryId, entry.id)
                                        set(ActivityDataT.key, k)
                                        set(ActivityDataT.value, v)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            override suspend fun list(subject: Subject) =
                io {
                    val rows =
                        from(ActivityT)
                            .select()
                            .where { (ActivityT.subjectType eq subject.type.name) and (ActivityT.subjectId eq subject.id) }
                            .orderBy(ActivityT.at.asc(), ActivityT.id.asc())
                            .rows(ActivityT.columns)
                    val data =
                        if (rows.isEmpty()) {
                            emptyMap()
                        } else {
                            from(ActivityDataT)
                                .select()
                                .where {
                                    ActivityDataT.entryId inList
                                        rows.map { it[ActivityT.id]!! }
                                }.map { it[ActivityDataT.entryId]!! to (it[ActivityDataT.key]!! to it[ActivityDataT.value]!!) }
                                .groupBy(
                                    { it.first },
                                    { it.second },
                                )
                        }
                    val actors = actors(rows.map { it[ActivityT.actor] })
                    rows.map { r ->
                        ActivityEntry(
                            r[ActivityT.id]!!,
                            subject,
                            r[ActivityT.at]!!,
                            ActivityKind.valueOf(r[ActivityT.kind]!!),
                            actors.getValue(r[ActivityT.actor]!!),
                            r[ActivityT.text]!!,
                            data[r[ActivityT.id]!!].orEmpty().toMap(),
                        )
                    }
                }
        }

    // ---- team links ----

    private fun Database.teamsOf(
        t: TeamLinksT,
        keys: List<UUID>,
    ) = from(t)
        .select()
        .where { t.ownerId inList keys }
        .orderBy(t.ordinal.asc())
        .map { it[t.ownerId]!! to it[t.teamId]!! }
        .groupBy({ it.first }, { it.second })

    private fun Database.linkTeams(
        t: TeamLinksT,
        id: UUID,
        teamIds: List<UUID>,
    ) {
        delete(t) { it.ownerId eq id }
        if (teamIds.isNotEmpty()) {
            batchInsert(t) {
                teamIds.distinct().forEachIndexed {
                    n,
                    team,
                    ->
                    item {
                        set(t.ownerId, id)
                        set(t.teamId, team)
                        set(t.ordinal, n)
                    }
                }
            }
        }
    }

    private fun linkedTo(
        t: TeamLinksT,
        teams: Collection<UUID>,
    ) = db.from(t).selectDistinct(t.ownerId).where { t.teamId inList teams }

    // ---- alerts ----

    private fun Database.alerts(rows: List<Row>): List<Alert> {
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[AlertsT.id]!! }
        val labels =
            from(AlertLabelsT)
                .select()
                .where { AlertLabelsT.alertId inList keys }
                .map { it[AlertLabelsT.alertId]!! to (it[AlertLabelsT.key]!! to it[AlertLabelsT.value]!!) }
                .groupBy({ it.first }, { it.second })
        val teams = teamsOf(AlertTeamsT, keys)
        val actors = actors(rows.flatMap { listOf(it[AlertsT.acknowledgedBy], it[AlertsT.resolvedBy]) })
        return rows.map { r ->
            val id = r[AlertsT.id]!!
            Alert(
                id = id,
                fingerprint = r[AlertsT.fingerprint]!!,
                source = r[AlertsT.source]!!,
                title = r[AlertsT.title]!!,
                description = r[AlertsT.description]!!,
                severity = Severity.valueOf(r[AlertsT.severity]!!),
                status = AlertStatus.valueOf(r[AlertsT.status]!!),
                teamIds = teams[id].orEmpty(),
                labels = labels[id].orEmpty().toMap(),
                externalUrl = r[AlertsT.externalUrl],
                runbookUrl = r[AlertsT.runbookUrl],
                incidentId = r[AlertsT.incidentId],
                firstSeenAt = r[AlertsT.firstSeenAt]!!,
                lastSeenAt = r[AlertsT.lastSeenAt]!!,
                firingSince = r[AlertsT.firingSince],
                count = r[AlertsT.count]!!,
                acknowledgedBy = r[AlertsT.acknowledgedBy]?.let(actors::getValue),
                resolvedAt = r[AlertsT.resolvedAt],
                resolvedBy = r[AlertsT.resolvedBy]?.let(actors::getValue),
                resolvedUnderRunbook = r[AlertsT.resolvedUnderRunbook],
                version = r[AlertsT.version]!!,
            )
        }
    }

    private fun alertConditions(f: AlertFilter): List<ColumnDeclaring<Boolean>>? {
        val c = mutableListOf<ColumnDeclaring<Boolean>>()
        if (f.statuses.isNotEmpty()) c += AlertsT.status inList f.statuses.map { it.name }
        if (f.severities.isNotEmpty()) c += AlertsT.severity inList f.severities.map { it.name }
        if (f.teamIds.isNotEmpty()) {
            c += AlertsT.id inList
                linkedTo(
                    AlertTeamsT,
                    f.teamIds.toSet().ifEmpty { return null },
                )
        }
        f.from?.let { c += AlertsT.firstSeenAt greaterEq it }
        f.to?.let { c += AlertsT.firstSeenAt less it }
        containing(f.query)?.let { c += AlertsT.title ilike it }
        return c
    }

    private fun teamKey(teamIds: List<UUID>) = teamIds.sorted().joinToString(",")

    private val alertRows = Alerts()
    override val alerts: AlertRepository = alertRows

    /** Open, so the Spring cache can proxy it. */
    open inner class Alerts : AlertRepository {
        override suspend fun get(id: UUID) =
            io { alerts(from(AlertsT).select().where { AlertsT.id eq id }.rows(AlertsT.columns)).firstOrNull() }

        override suspend fun latestByFingerprint(
            teamIds: List<UUID>,
            fingerprint: String,
        ) = io {
            alerts(
                from(AlertsT)
                    .select()
                    .where { (AlertsT.teamKey eq teamKey(teamIds)) and (AlertsT.fingerprint eq fingerprint) }
                    .orderBy(AlertsT.firstSeenAt.desc())
                    .limit(1)
                    .rows(AlertsT.columns),
            ).firstOrNull()
        }

        override suspend fun save(
            alert: Alert,
            expectedVersion: Long?,
        ) {
            val a = alert
            io(unique = if (expectedVersion == null) "Alert exists" else "Another alert with this fingerprint is open") {
                useTransaction {
                    versioned(
                        AlertsT,
                        AlertsT.id,
                        AlertsT.version,
                        a.id,
                        expectedVersion,
                        "The alert changed. Reload and try again.",
                    ) {
                        set(AlertsT.id, a.id)
                        set(AlertsT.fingerprint, a.fingerprint)
                        set(AlertsT.source, a.source)
                        set(AlertsT.title, a.title)
                        set(AlertsT.description, a.description)
                        set(AlertsT.severity, a.severity.name)
                        set(AlertsT.status, a.status.name)
                        set(AlertsT.teamKey, teamKey(a.teamIds))
                        set(AlertsT.externalUrl, a.externalUrl)
                        set(AlertsT.runbookUrl, a.runbookUrl)
                        set(AlertsT.incidentId, a.incidentId)
                        set(AlertsT.firstSeenAt, a.firstSeenAt)
                        set(AlertsT.lastSeenAt, a.lastSeenAt)
                        set(AlertsT.firingSince, a.firingSince)
                        set(AlertsT.count, a.count)
                        set(AlertsT.acknowledgedBy, a.acknowledgedBy)
                        set(AlertsT.resolvedAt, a.resolvedAt)
                        set(AlertsT.resolvedBy, a.resolvedBy)
                        set(AlertsT.resolvedUnderRunbook, a.resolvedUnderRunbook)
                        set(AlertsT.version, a.version)
                    }
                    linkTeams(AlertTeamsT, a.id, a.teamIds)
                    delete(AlertLabelsT) { it.alertId eq a.id }
                    if (a.labels.isNotEmpty()) {
                        batchInsert(AlertLabelsT) {
                            a.labels.forEach { (k, v) ->
                                item {
                                    set(AlertLabelsT.alertId, a.id)
                                    set(AlertLabelsT.key, k)
                                    set(AlertLabelsT.value, v)
                                }
                            }
                        }
                    }
                }
            }
        }

        override suspend fun list(
            filter: AlertFilter,
            cursor: String?,
            limit: Int,
        ): Page<Alert> {
            val c = alertConditions(filter) ?: return Page(emptyList())
            val all =
                c +
                    listOfNotNull(
                        cursor?.let(AlertPosition::of)?.let { (at, id) ->
                            (AlertsT.firstSeenAt less at) or ((AlertsT.firstSeenAt eq at) and (AlertsT.id less id))
                        },
                    )
            return io {
                alerts(
                    from(AlertsT)
                        .select()
                        .whereWithConditions {
                            it += all
                        }.orderBy(AlertsT.firstSeenAt.desc(), AlertsT.id.desc())
                        .limit(limit + 1)
                        .rows(AlertsT.columns),
                )
            }.page(limit) { AlertPosition(it).toString() }
        }

        override suspend fun count(filter: AlertFilter): Long {
            val c = alertConditions(filter) ?: return 0
            return io {
                from(AlertsT)
                    .select(count(AlertsT.id))
                    .whereWithConditions { it += c }
                    .map { it.getLong(1) }
                    .first()
            }
        }

        /** Days are UTC days: the report transaction sets its time zone. */
        suspend fun counts(filter: AlertFilter): List<AlertCount> {
            val c = alertConditions(filter) ?: return emptyList()
            val day = AlertsT.firstSeenAt.cast(LocalDateSqlType)
            return io(reportDb) {
                useTransaction {
                    useConnection { it.createStatement().use { s -> s.execute("set local time zone 'UTC'") } }
                    val teams = filter.teamIds.toSet()
                    from(AlertsT)
                        .innerJoin(AlertTeamsT, on = AlertTeamsT.ownerId eq AlertsT.id)
                        .select(AlertTeamsT.teamId, day, count(), count(AlertsT.incidentId))
                        .whereWithConditions {
                            it += c
                            if (teams.isNotEmpty()) it += AlertTeamsT.teamId inList teams
                        }.groupBy(AlertTeamsT.teamId, day)
                        .map {
                            AlertCount(
                                it[AlertTeamsT.teamId]!!,
                                it.getObject(2, LocalDate::class.java)!!,
                                it.getInt(3),
                                it.getInt(4),
                            )
                        }
                }
            }
        }
    }

    override val reportSource: ReportSource =
        object : ReportSource {
            override suspend fun incidents(
                filter: IncidentFilter,
                consumer: (Incident) -> Unit,
            ) = incidentRows.scan(filter, consumer)

            override suspend fun alertCounts(filter: AlertFilter) = alertRows.counts(filter)
        }

    // ---- agents ----

    private fun Database.agents(where: () -> ColumnDeclaring<Boolean>): List<Agent> {
        val rows =
            from(AgentsT)
                .select()
                .where(where)
                .orderBy(AgentsT.createdAt.asc(), AgentsT.id.asc())
                .rows(AgentsT.columns)
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[AgentsT.id]!! }
        val actions =
            from(AgentActionsT)
                .select()
                .where { AgentActionsT.agentId inList keys }
                .map { it[AgentActionsT.agentId]!! to AgentAction.valueOf(it[AgentActionsT.action]!!) }
                .groupBy({ it.first }, { it.second })
        val memberships =
            from(AgentTeamsT)
                .select()
                .where { AgentTeamsT.agentId inList keys }
                .map {
                    it[AgentTeamsT.agentId]!! to (it[AgentTeamsT.teamId]!! to TeamRole.valueOf(it[AgentTeamsT.role]!!))
                }.groupBy({ it.first }, { it.second })
        val teams =
            from(AgentTriggerTeamsT)
                .select()
                .where { AgentTriggerTeamsT.agentId inList keys }
                .orderBy(AgentTriggerTeamsT.position.asc())
                .map {
                    (it[AgentTriggerTeamsT.agentId]!! to it[AgentTriggerTeamsT.ordinal]!!) to it[AgentTriggerTeamsT.teamId]!!
                }.groupBy({ it.first }, { it.second })
        val triggers =
            from(AgentTriggersT)
                .select()
                .where { AgentTriggersT.agentId inList keys }
                .orderBy(AgentTriggersT.ordinal.asc())
                .map { t ->
                    val agent = t[AgentTriggersT.agentId]!!
                    agent to
                        AgentTrigger(
                            TriggerEvent.valueOf(t[AgentTriggersT.event]!!),
                            Severity.valueOf(t[AgentTriggersT.minSeverity]!!),
                            teams[agent to t[AgentTriggersT.ordinal]!!].orEmpty(),
                            AgentAction.valueOf(t[AgentTriggersT.action]!!),
                        )
                }.groupBy({ it.first }, { it.second })
        return rows.map { r ->
            val id = r[AgentsT.id]!!
            Agent(
                id,
                r[AgentsT.name]!!,
                r[AgentsT.description]!!,
                AgentKind.valueOf(r[AgentsT.kind]!!),
                Delivery.valueOf(r[AgentsT.delivery]!!),
                r[AgentsT.endpointUrl],
                r[AgentsT.secretSealed]!!,
                actions[id].orEmpty().toSet(),
                triggers[id].orEmpty(),
                OrgRole.valueOf(r[AgentsT.role]!!),
                r[AgentsT.enabled]!!,
                r[AgentsT.instructions]!!,
                r[AgentsT.clientId],
                memberships[id].orEmpty().toMap(),
                r[AgentsT.createdAt]!!,
                r[AgentsT.updatedAt]!!,
            )
        }
    }

    override val agents: AgentRepository = Agents()

    /** Open, so the Spring cache can proxy it. */
    open inner class Agents : AgentRepository {
        override suspend fun get(id: UUID) = io { agents { AgentsT.id eq id }.firstOrNull() }

        override suspend fun list() = io { agents { AgentsT.id.isNotNull() } }

        override suspend fun byClientId(clientId: String) = io { agents { AgentsT.clientId eq clientId }.firstOrNull() }

        override suspend fun save(agent: Agent) {
            val a = agent
            io(unique = "An agent with this client exists") {
                useTransaction {
                    upsert(AgentsT, AgentsT.id) {
                        set(AgentsT.id, a.id)
                        set(AgentsT.name, a.name)
                        set(AgentsT.description, a.description)
                        set(AgentsT.kind, a.kind.name)
                        set(AgentsT.delivery, a.delivery.name)
                        set(AgentsT.endpointUrl, a.endpointUrl)
                        set(AgentsT.secretSealed, a.secretSealed)
                        set(AgentsT.role, a.role.name)
                        set(AgentsT.enabled, a.enabled)
                        set(AgentsT.instructions, a.instructions)
                        set(AgentsT.clientId, a.clientId)
                        set(AgentsT.createdAt, a.createdAt)
                        set(AgentsT.updatedAt, a.updatedAt)
                    }
                    delete(AgentTeamsT) { it.agentId eq a.id }
                    if (a.teams.isNotEmpty()) {
                        batchInsert(AgentTeamsT) {
                            a.teams.forEach { (team, role) ->
                                item {
                                    set(AgentTeamsT.agentId, a.id)
                                    set(AgentTeamsT.teamId, team)
                                    set(AgentTeamsT.role, role.name)
                                }
                            }
                        }
                    }
                    delete(AgentActionsT) { it.agentId eq a.id }
                    if (a.actions.isNotEmpty()) {
                        batchInsert(AgentActionsT) {
                            a.actions.forEach { x ->
                                item {
                                    set(AgentActionsT.agentId, a.id)
                                    set(AgentActionsT.action, x.name)
                                }
                            }
                        }
                    }
                    delete(AgentTriggersT) { it.agentId eq a.id }
                    if (a.triggers.isNotEmpty()) {
                        batchInsert(AgentTriggersT) {
                            a.triggers.forEachIndexed { n, t ->
                                item {
                                    set(AgentTriggersT.agentId, a.id)
                                    set(AgentTriggersT.ordinal, n)
                                    set(AgentTriggersT.event, t.event.name)
                                    set(AgentTriggersT.minSeverity, t.minSeverity.name)
                                    set(AgentTriggersT.action, t.action.name)
                                }
                            }
                        }
                    }
                    val teams =
                        a.triggers.flatMapIndexed { n, t -> t.teamIds.mapIndexed { p, team -> Triple(n, p, team) } }
                    if (teams.isNotEmpty()) {
                        batchInsert(AgentTriggerTeamsT) {
                            teams.forEach { (n, p, team) ->
                                item {
                                    set(AgentTriggerTeamsT.agentId, a.id)
                                    set(AgentTriggerTeamsT.ordinal, n)
                                    set(AgentTriggerTeamsT.position, p)
                                    set(AgentTriggerTeamsT.teamId, team)
                                }
                            }
                        }
                    }
                }
            }
        }

        override suspend fun delete(id: UUID) {
            io(foreign = IN_USE) {
                useTransaction {
                    delete(ActorsT) { it.agentId eq id }
                    delete(AgentsT) { it.id eq id }
                }
            }
        }
    }

    /** The agent name, the subject label and the runbook title come from their rows. */
    private fun Database.runs(rows: List<Row>): List<AgentRun> {
        if (rows.isEmpty()) return emptyList()
        val incidentIds = rows.mapNotNull { it[RunsT.subjectIncidentId] }.toSet()
        val alertIds = rows.mapNotNull { it[RunsT.subjectAlertId] }.toSet()
        val runbookIds = rows.mapNotNull { it[RunsT.runbookId] }.toSet()
        val incidentKeys =
            if (incidentIds.isEmpty()) {
                emptyMap()
            } else {
                from(IncidentsT)
                    .select(IncidentsT.id, IncidentsT.keyPrefix, IncidentsT.number)
                    .where { IncidentsT.id inList incidentIds }
                    .associate {
                        it[IncidentsT.id]!! to
                            IncidentKey(it[IncidentsT.keyPrefix]!!, it[IncidentsT.number]!!).toString()
                    }
            }
        val alertTitles =
            if (alertIds.isEmpty()) {
                emptyMap()
            } else {
                from(AlertsT)
                    .select(AlertsT.id, AlertsT.title)
                    .where { AlertsT.id inList alertIds }
                    .associate { it[AlertsT.id]!! to it[AlertsT.title]!!.take(80) }
            }
        val runbookTitles =
            if (runbookIds.isEmpty()) {
                emptyMap()
            } else {
                from(RunbooksT)
                    .select(RunbooksT.id, RunbooksT.title)
                    .where { RunbooksT.id inList runbookIds }
                    .associate { it[RunbooksT.id]!! to it[RunbooksT.title]!! }
            }
        val actors =
            actors(
                rows.flatMap { listOf(it[RunsT.requestedBy], it[RunsT.approvedBy]) },
            )
        val agentIds = rows.map { it[RunsT.agentId]!! }.toSet()
        val agentNames =
            from(AgentsT)
                .select(AgentsT.id, AgentsT.name)
                .where { AgentsT.id inList agentIds }
                .associate { it[AgentsT.id]!! to it[AgentsT.name]!! }
        return rows.map { r ->
            val kind = SubjectKind.valueOf(r[RunsT.subjectKind]!!)
            val subject = if (kind == SubjectKind.INCIDENT) r[RunsT.subjectIncidentId]!! else r[RunsT.subjectAlertId]!!
            AgentRun(
                id = r[RunsT.id]!!,
                agentId = r[RunsT.agentId]!!,
                agentName = agentNames.getValue(r[RunsT.agentId]!!),
                action = AgentAction.valueOf(r[RunsT.action]!!),
                subjectKind = kind,
                subjectId = subject,
                subjectLabel =
                    (
                        if (kind ==
                            SubjectKind.INCIDENT
                        ) {
                            incidentKeys[subject]
                        } else {
                            alertTitles[subject]
                        }
                    ).orEmpty(),
                status = RunStatus.valueOf(r[RunsT.status]!!),
                trigger = RunTrigger.valueOf(r[RunsT.trigger]!!),
                requestedBy = actors.getValue(r[RunsT.requestedBy]!!),
                onBehalfOf = r[RunsT.onBehalfOf],
                prompt = r[RunsT.prompt]!!,
                output = r[RunsT.output]!!,
                error = r[RunsT.error]!!,
                createdAt = r[RunsT.createdAt]!!,
                startedAt = r[RunsT.startedAt],
                lastReportAt = r[RunsT.lastReportAt],
                finishedAt = r[RunsT.finishedAt],
                traceId = r[RunsT.traceId]!!,
                requiresApproval = r[RunsT.requiresApproval]!!,
                approvedBy = r[RunsT.approvedBy]?.let(actors::getValue),
                approvedAt = r[RunsT.approvedAt],
                alertId = r[RunsT.alertId],
                runbookId = r[RunsT.runbookId],
                runbookTitle = r[RunsT.runbookId]?.let { runbookTitles[it] }.orEmpty(),
                raisedAt = r[RunsT.raisedAt],
                delegationId = r[RunsT.delegationId],
                delegatedTokenSealed = r[RunsT.delegatedTokenSealed]!!,
                version = r[RunsT.version]!!,
            )
        }
    }

    override val runs =
        object : RunRepository {
            private fun Database.where(condition: () -> ColumnDeclaring<Boolean>) =
                runs(from(RunsT).select().where(condition).rows(RunsT.columns))

            override suspend fun get(id: UUID) = io { where { RunsT.id eq id }.firstOrNull() }

            override suspend fun save(
                run: AgentRun,
                expectedVersion: Long?,
            ) {
                val r = run
                io(unique = "Run exists") {
                    versioned(RunsT, RunsT.id, RunsT.version, r.id, expectedVersion, "The run changed") {
                        set(RunsT.id, r.id)
                        set(RunsT.agentId, r.agentId)
                        set(RunsT.action, r.action.name)
                        set(RunsT.subjectKind, r.subjectKind.name)
                        set(RunsT.subjectIncidentId, r.subjectId.takeIf { r.subjectKind == SubjectKind.INCIDENT })
                        set(RunsT.subjectAlertId, r.subjectId.takeIf { r.subjectKind == SubjectKind.ALERT })
                        set(RunsT.status, r.status.name)
                        set(RunsT.trigger, r.trigger.name)
                        set(RunsT.requestedBy, r.requestedBy)
                        set(RunsT.onBehalfOf, r.onBehalfOf)
                        set(RunsT.prompt, r.prompt)
                        set(RunsT.output, r.output)
                        set(RunsT.error, r.error)
                        set(RunsT.createdAt, r.createdAt)
                        set(RunsT.startedAt, r.startedAt)
                        set(RunsT.lastReportAt, r.lastReportAt)
                        set(RunsT.finishedAt, r.finishedAt)
                        set(RunsT.traceId, r.traceId)
                        set(RunsT.requiresApproval, r.requiresApproval)
                        set(RunsT.approvedBy, r.approvedBy)
                        set(RunsT.approvedAt, r.approvedAt)
                        set(RunsT.alertId, r.alertId)
                        set(RunsT.runbookId, r.runbookId)
                        set(RunsT.raisedAt, r.raisedAt)
                        set(RunsT.delegationId, r.delegationId)
                        set(RunsT.delegatedTokenSealed, r.delegatedTokenSealed)
                        set(RunsT.version, r.version)
                    }
                }
            }

            override suspend fun bySubject(subjectId: UUID) =
                io {
                    where { (RunsT.subjectIncidentId eq subjectId) or (RunsT.subjectAlertId eq subjectId) }
                }

            override suspend fun recent(limit: Int) =
                io {
                    runs(
                        from(RunsT)
                            .select()
                            .orderBy(RunsT.createdAt.desc())
                            .limit(limit)
                            .rows(RunsT.columns),
                    )
                }

            override suspend fun active() = io { where { RunsT.status inList ACTIVE_RUNS } }

            override suspend fun byDelegation(delegationId: String) = io { where { RunsT.delegationId eq delegationId }.firstOrNull() }

            override suspend fun claim(
                agentId: UUID,
                limit: Int,
                at: Instant,
            ): List<AgentRun> =
                io {
                    useTransaction {
                        val keys =
                            from(RunsT)
                                .select(RunsT.id)
                                .where { (RunsT.agentId eq agentId) and (RunsT.status eq RunStatus.QUEUED.name) }
                                .orderBy(
                                    RunsT.createdAt.asc(),
                                ).limit(limit)
                                .locking(LockingMode.FOR_UPDATE, wait = LockingWait.SKIP_LOCKED)
                                .map { it[RunsT.id]!! }
                        if (keys.isEmpty()) return@useTransaction emptyList()
                        update(RunsT) {
                            set(RunsT.status, RunStatus.DISPATCHED.name)
                            set(RunsT.startedAt, at)
                            set(RunsT.version, RunsT.version + 1L)
                            where { RunsT.id inList keys }
                        }
                        where { RunsT.id inList keys }.sortedBy { it.createdAt }
                    }
                }
        }

    override val mcpServers =
        object : McpServerRepository {
            private fun Database.load(where: () -> ColumnDeclaring<Boolean>): List<McpServerConfig> {
                val rows =
                    from(McpServersT)
                        .select()
                        .where(where)
                        .orderBy(McpServersT.createdAt.asc(), McpServersT.id.asc())
                        .rows(McpServersT.columns)
                if (rows.isEmpty()) return emptyList()
                val tools =
                    from(McpServerToolsT)
                        .select()
                        .where {
                            McpServerToolsT.serverId inList rows.map { it[McpServersT.id]!! }
                        }.orderBy(McpServerToolsT.ordinal.asc())
                        .map { it[McpServerToolsT.serverId]!! to it[McpServerToolsT.tool]!! }
                        .groupBy({ it.first }, { it.second })
                return rows.map { r ->
                    McpServerConfig(
                        r[McpServersT.id]!!,
                        r[McpServersT.name]!!,
                        r[McpServersT.url]!!,
                        r[McpServersT.headerName]!!,
                        r[McpServersT.credentialSealed]!!,
                        tools[r[McpServersT.id]!!].orEmpty(),
                        r[McpServersT.enabled]!!,
                        r[McpServersT.createdAt]!!,
                        r[McpServersT.useAgentIdentity]!!,
                    )
                }
            }

            override suspend fun get(id: UUID) = io { load { McpServersT.id eq id }.firstOrNull() }

            override suspend fun list() = io { load { McpServersT.id.isNotNull() } }

            override suspend fun save(server: McpServerConfig) {
                val s = server
                io {
                    useTransaction {
                        upsert(McpServersT, McpServersT.id) {
                            set(McpServersT.id, s.id)
                            set(McpServersT.name, s.name)
                            set(McpServersT.url, s.url)
                            set(McpServersT.headerName, s.headerName)
                            set(McpServersT.credentialSealed, s.credentialSealed)
                            set(McpServersT.enabled, s.enabled)
                            set(McpServersT.createdAt, s.createdAt)
                            set(McpServersT.useAgentIdentity, s.useAgentIdentity)
                        }
                        delete(McpServerToolsT) { it.serverId eq s.id }
                        if (s.toolAllowlist.isNotEmpty()) {
                            batchInsert(McpServerToolsT) {
                                s.toolAllowlist.forEachIndexed {
                                    n,
                                    t,
                                    ->
                                    item {
                                        set(McpServerToolsT.serverId, s.id)
                                        set(McpServerToolsT.ordinal, n)
                                        set(McpServerToolsT.tool, t)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            override suspend fun delete(id: UUID) {
                io(foreign = IN_USE) { delete(McpServersT) { it.id eq id } }
            }
        }

    override val config =
        object : LlmConfigRepository {
            override suspend fun llm() =
                io {
                    val r = from(LlmConfigT).select().rows(LlmConfigT.columns).firstOrNull() ?: return@io null
                    val params =
                        from(LlmConfigParamsT).select().map {
                            Triple(
                                it[LlmConfigParamsT.kind]!!,
                                it[LlmConfigParamsT.key]!!,
                                it[LlmConfigParamsT.value]!!,
                            )
                        }
                    LlmConfig(
                        r[LlmConfigT.provider]!!,
                        r[LlmConfigT.model]!!,
                        r[LlmConfigT.apiKeySealed]!!,
                        r[LlmConfigT.baseUrl]!!,
                        r[LlmConfigT.effort]!!,
                        r[LlmConfigT.enabled]!!,
                        r[LlmConfigT.authStyle]?.let(AuthStyle::valueOf),
                        CredentialMode.valueOf(r[LlmConfigT.credential]!!),
                        r[LlmConfigT.tokenUrl]!!,
                        r[LlmConfigT.issuer]!!,
                        OAuthGrant.valueOf(r[LlmConfigT.grant]!!),
                        ClientAuth.valueOf(r[LlmConfigT.clientAuth]!!),
                        r[LlmConfigT.clientId]!!,
                        r[LlmConfigT.clientSecretSealed]!!,
                        r[LlmConfigT.assertionFile]!!,
                        r[LlmConfigT.tokenFile]!!,
                        r[LlmConfigT.scope]!!,
                        params.filter { it.first == "TOKEN" }.associate { it.second to it.third },
                        params.filter { it.first == "HEADER" }.associate {
                            it.second to
                                it.third
                        },
                    )
                }

            override suspend fun saveLlm(config: LlmConfig) {
                val c = config
                io {
                    useTransaction {
                        upsert(LlmConfigT, LlmConfigT.id) {
                            set(LlmConfigT.id, true)
                            set(LlmConfigT.provider, c.provider)
                            set(LlmConfigT.model, c.model)
                            set(LlmConfigT.apiKeySealed, c.apiKeySealed)
                            set(LlmConfigT.baseUrl, c.baseUrl)
                            set(LlmConfigT.effort, c.effort)
                            set(LlmConfigT.enabled, c.enabled)
                            set(LlmConfigT.authStyle, c.authStyle?.name)
                            set(LlmConfigT.credential, c.credential.name)
                            set(LlmConfigT.tokenUrl, c.tokenUrl)
                            set(LlmConfigT.issuer, c.issuer)
                            set(LlmConfigT.grant, c.grant.name)
                            set(LlmConfigT.clientAuth, c.clientAuth.name)
                            set(LlmConfigT.clientId, c.clientId)
                            set(LlmConfigT.clientSecretSealed, c.clientSecretSealed)
                            set(LlmConfigT.assertionFile, c.assertionFile)
                            set(LlmConfigT.tokenFile, c.tokenFile)
                            set(LlmConfigT.scope, c.scope)
                        }
                        deleteAll(LlmConfigParamsT)
                        val params =
                            c.tokenParams.map { Triple("TOKEN", it.key, it.value) } +
                                c.headers.map {
                                    Triple(
                                        "HEADER",
                                        it.key,
                                        it.value,
                                    )
                                }
                        if (params.isNotEmpty()) {
                            batchInsert(LlmConfigParamsT) {
                                params.forEach { (kind, k, v) ->
                                    item {
                                        set(LlmConfigParamsT.configId, true)
                                        set(LlmConfigParamsT.kind, kind)
                                        set(LlmConfigParamsT.key, k)
                                        set(LlmConfigParamsT.value, v)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    // ---- on-call ----

    private fun Database.schedules(where: () -> ColumnDeclaring<Boolean>): List<Schedule> {
        val rows =
            from(SchedulesT)
                .select()
                .where(where)
                .orderBy(SchedulesT.createdAt.asc(), SchedulesT.id.asc())
                .rows(SchedulesT.columns)
        if (rows.isEmpty()) return emptyList()
        val teams = teamsOf(ScheduleTeamsT, rows.map { it[SchedulesT.id]!! })
        val keys = rows.map { it[SchedulesT.id]!! }
        val people =
            from(ParticipantsT)
                .select()
                .where { ParticipantsT.scheduleId inList keys }
                .orderBy(ParticipantsT.ordinal.asc())
                .map { (it[ParticipantsT.scheduleId]!! to it[ParticipantsT.rotation]!!) to it[ParticipantsT.userId]!! }
                .groupBy(
                    { it.first },
                    { it.second },
                )
        val windows =
            from(RotationWindowsT)
                .select()
                .where { RotationWindowsT.scheduleId inList keys }
                .orderBy(RotationWindowsT.ordinal.asc())
                .map {
                    (it[RotationWindowsT.scheduleId]!! to it[RotationWindowsT.rotation]!!) to
                        DailyWindow(
                            minute(it[RotationWindowsT.startMinute]!!),
                            minute(it[RotationWindowsT.endMinute]!!),
                        )
                }.groupBy({ it.first }, { it.second })
        val rotations =
            from(RotationsT)
                .select()
                .where { RotationsT.scheduleId inList keys }
                .orderBy(RotationsT.ordinal.asc())
                .map {
                    val key = it[RotationsT.scheduleId]!! to it[RotationsT.ordinal]!!
                    key.first to
                        ScheduleRotation(
                            it[RotationsT.name]!!,
                            it[RotationsT.startsAt]!!,
                            it[RotationsT.periodLength]!!,
                            PeriodUnit.valueOf(it[RotationsT.periodUnit]!!),
                            people[key].orEmpty(),
                            windows[key].orEmpty(),
                        )
                }.groupBy({ it.first }, { it.second })
        return rows.map { r ->
            val id = r[SchedulesT.id]!!
            Schedule(
                id,
                teams[id].orEmpty(),
                r[SchedulesT.name]!!,
                r[SchedulesT.timeZone]!!,
                rotations[id].orEmpty(),
                r[SchedulesT.description]!!,
                r[SchedulesT.createdAt]!!,
                r[SchedulesT.updatedAt]!!,
                r[SchedulesT.version]!!,
            )
        }
    }

    override val schedules =
        object : ScheduleRepository {
            override suspend fun get(id: UUID) = io { schedules { SchedulesT.id eq id }.firstOrNull() }

            override suspend fun byTeam(teamId: UUID) =
                io {
                    schedules {
                        SchedulesT.id inList
                            linkedTo(ScheduleTeamsT, listOf(teamId))
                    }
                }

            override suspend fun list() = io { schedules { SchedulesT.id.isNotNull() } }

            override suspend fun delete(id: UUID) {
                io(foreign = IN_USE) { delete(SchedulesT) { it.id eq id } }
            }

            override suspend fun save(
                schedule: Schedule,
                expectedVersion: Long?,
            ) {
                val s = schedule
                io(unique = "Schedule exists") {
                    useTransaction {
                        versioned(
                            SchedulesT,
                            SchedulesT.id,
                            SchedulesT.version,
                            s.id,
                            expectedVersion,
                            "The schedule changed. Reload and try again.",
                        ) {
                            set(SchedulesT.id, s.id)
                            set(SchedulesT.name, s.name)
                            set(SchedulesT.timeZone, s.timeZone)
                            set(SchedulesT.description, s.description)
                            set(SchedulesT.createdAt, s.createdAt)
                            set(SchedulesT.updatedAt, s.updatedAt)
                            set(SchedulesT.version, s.version)
                        }
                        linkTeams(ScheduleTeamsT, s.id, s.teamIds)
                        delete(RotationsT) { it.scheduleId eq s.id }
                        if (s.rotations.isNotEmpty()) {
                            batchInsert(RotationsT) {
                                s.rotations.forEachIndexed { n, r ->
                                    item {
                                        set(RotationsT.scheduleId, s.id)
                                        set(RotationsT.ordinal, n)
                                        set(RotationsT.name, r.name)
                                        set(RotationsT.startsAt, r.startsAt)
                                        set(RotationsT.periodLength, r.periodLength)
                                        set(RotationsT.periodUnit, r.periodUnit.name)
                                    }
                                }
                            }
                        }
                        if (s.rotations.any { it.participants.isNotEmpty() }) {
                            batchInsert(ParticipantsT) {
                                s.rotations.forEachIndexed { n, r ->
                                    r.participants.forEachIndexed { i, u ->
                                        item {
                                            set(ParticipantsT.scheduleId, s.id)
                                            set(ParticipantsT.rotation, n)
                                            set(ParticipantsT.ordinal, i)
                                            set(ParticipantsT.userId, u)
                                        }
                                    }
                                }
                            }
                        }
                        if (s.rotations.any { it.windows.isNotEmpty() }) {
                            batchInsert(RotationWindowsT) {
                                s.rotations.forEachIndexed { n, r ->
                                    r.windows.forEachIndexed { i, w ->
                                        item {
                                            set(RotationWindowsT.scheduleId, s.id)
                                            set(RotationWindowsT.rotation, n)
                                            set(RotationWindowsT.ordinal, i)
                                            set(RotationWindowsT.startMinute, w.start.hour * 60 + w.start.minute)
                                            set(
                                                RotationWindowsT.endMinute,
                                                w.end.hour * 60 + w.end.minute,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    override val overrides =
        object : OverrideRepository {
            private fun Database.load(where: () -> ColumnDeclaring<Boolean>): List<ScheduleOverride> {
                val rows =
                    from(
                        OverridesT,
                    ).select()
                        .where(where)
                        .orderBy(OverridesT.createdAt.asc(), OverridesT.id.asc())
                        .rows(OverridesT.columns)
                return rows.map { r ->
                    ScheduleOverride(
                        r[OverridesT.id]!!,
                        r[OverridesT.scheduleId]!!,
                        r[OverridesT.userId]!!,
                        r[OverridesT.startsAt]!!,
                        r[OverridesT.endsAt]!!,
                        r[OverridesT.reason]!!,
                        r[OverridesT.createdBy]!!,
                        r[OverridesT.createdAt]!!,
                    )
                }
            }

            override suspend fun get(id: UUID) = io { load { OverridesT.id eq id }.firstOrNull() }

            override suspend fun save(override: ScheduleOverride) {
                val o = override
                io {
                    upsert(OverridesT, OverridesT.id) {
                        set(OverridesT.id, o.id)
                        set(OverridesT.scheduleId, o.scheduleId)
                        set(OverridesT.userId, o.userId)
                        set(OverridesT.startsAt, o.startsAt)
                        set(OverridesT.endsAt, o.endsAt)
                        set(OverridesT.reason, o.reason)
                        set(OverridesT.createdBy, o.createdBy)
                        set(OverridesT.createdAt, o.createdAt)
                    }
                }
            }

            override suspend fun delete(id: UUID) {
                io { delete(OverridesT) { it.id eq id } }
            }

            override suspend fun overlapping(
                scheduleId: UUID,
                from: Instant,
                to: Instant,
            ) = io {
                load { (OverridesT.scheduleId eq scheduleId) and (OverridesT.endsAt greater from) and (OverridesT.startsAt less to) }
            }

            override suspend fun endingAfter(
                teamId: UUID,
                userId: UUID,
                after: Instant,
            ) = io {
                load {
                    (
                        OverridesT.scheduleId inList
                            linkedTo(
                                ScheduleTeamsT,
                                listOf(teamId),
                            )
                    ) and (OverridesT.userId eq userId) and
                        (OverridesT.endsAt greater after)
                }
            }
        }

    // ---- escalation ----

    private fun Database.policies(where: () -> ColumnDeclaring<Boolean>): List<EscalationPolicy> {
        val rows =
            from(PoliciesT)
                .select()
                .where(where)
                .orderBy(PoliciesT.createdAt.asc(), PoliciesT.id.asc())
                .rows(PoliciesT.columns)
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[PoliciesT.id]!! }
        val targets =
            from(TargetsT)
                .select()
                .where { TargetsT.policyId inList keys }
                .orderBy(TargetsT.ordinal.asc())
                .map { t ->
                    (t[TargetsT.policyId]!! to t[TargetsT.level]!!) to (
                        t[TargetsT.userId]?.let { EscalationTarget(TargetKind.USER, it) }
                            ?: EscalationTarget(TargetKind.SCHEDULE, t[TargetsT.scheduleId]!!)
                    )
                }.groupBy({ it.first }, { it.second })
        val levels =
            from(LevelsT)
                .select()
                .where { LevelsT.policyId inList keys }
                .orderBy(LevelsT.ordinal.asc())
                .map { l ->
                    val p = l[LevelsT.policyId]!!
                    p to EscalationLevel(l[LevelsT.delayMinutes]!!, targets[p to l[LevelsT.ordinal]!!].orEmpty())
                }.groupBy({ it.first }, { it.second })
        return rows.map { r ->
            EscalationPolicy(
                r[PoliciesT.id]!!,
                r[PoliciesT.teamId]!!,
                r[PoliciesT.name]!!,
                r[PoliciesT.description]!!,
                levels[r[PoliciesT.id]!!].orEmpty(),
                r[PoliciesT.repeat]!!,
                r[PoliciesT.teamDefault]!!,
                r[PoliciesT.createdAt]!!,
                r[PoliciesT.updatedAt]!!,
                r[PoliciesT.version]!!,
            )
        }
    }

    override val escalationPolicies =
        object : EscalationPolicyRepository {
            override suspend fun get(id: UUID) = io { policies { PoliciesT.id eq id }.firstOrNull() }

            override suspend fun byTeam(teamId: UUID) = io { policies { PoliciesT.teamId eq teamId } }

            override suspend fun delete(id: UUID) {
                io(foreign = IN_USE) { delete(PoliciesT) { it.id eq id } }
            }

            override suspend fun save(
                policy: EscalationPolicy,
                expectedVersion: Long?,
            ) {
                val p = policy
                io(unique = "Escalation policy exists") {
                    useTransaction {
                        versioned(
                            PoliciesT,
                            PoliciesT.id,
                            PoliciesT.version,
                            p.id,
                            expectedVersion,
                            "The escalation policy changed. Reload and try again.",
                        ) {
                            set(PoliciesT.id, p.id)
                            set(PoliciesT.teamId, p.teamId)
                            set(PoliciesT.name, p.name)
                            set(PoliciesT.description, p.description)
                            set(PoliciesT.repeat, p.repeat)
                            set(PoliciesT.teamDefault, p.teamDefault)
                            set(PoliciesT.createdAt, p.createdAt)
                            set(PoliciesT.updatedAt, p.updatedAt)
                            set(PoliciesT.version, p.version)
                        }
                        delete(LevelsT) { it.policyId eq p.id }
                        if (p.levels.isNotEmpty()) {
                            batchInsert(LevelsT) {
                                p.levels.forEachIndexed {
                                    n,
                                    l,
                                    ->
                                    item {
                                        set(LevelsT.policyId, p.id)
                                        set(LevelsT.ordinal, n)
                                        set(LevelsT.delayMinutes, l.delayMinutes)
                                    }
                                }
                            }
                        }
                        val targets =
                            p.levels.flatMapIndexed { n, l -> l.targets.mapIndexed { k, t -> Triple(n, k, t) } }
                        if (targets.isNotEmpty()) {
                            batchInsert(TargetsT) {
                                targets.forEach { (n, k, t) ->
                                    item {
                                        set(TargetsT.policyId, p.id)
                                        set(TargetsT.level, n)
                                        set(TargetsT.ordinal, k)
                                        set(TargetsT.userId, t.id.takeIf { t.kind == TargetKind.USER })
                                        set(
                                            TargetsT.scheduleId,
                                            t.id.takeIf {
                                                t.kind ==
                                                    TargetKind.SCHEDULE
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    /** The id of an escalation is its alert id; its team is the team of its policy. Pages are history: a save adds the new ones. */
    private fun Database.escalations(where: () -> ColumnDeclaring<Boolean>): List<Escalation> {
        val rows =
            from(
                EscalationsT,
            ).innerJoin(PoliciesT, on = EscalationsT.policyId eq PoliciesT.id)
                .select(EscalationsT.columns + PoliciesT.teamId)
                .where(where)
                .orderBy(EscalationsT.nextAt.asc(), EscalationsT.alertId.asc())
                .rows(EscalationsT.columns + PoliciesT.teamId)
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[EscalationsT.alertId]!! }
        val users =
            from(PageUsersT)
                .select()
                .where { PageUsersT.alertId inList keys }
                .orderBy(PageUsersT.position.asc())
                .map { (it[PageUsersT.alertId]!! to it[PageUsersT.page]!!) to it[PageUsersT.userId]!! }
                .groupBy({ it.first }, { it.second })
        val pages =
            from(PagesT)
                .select()
                .where { PagesT.alertId inList keys }
                .orderBy(PagesT.ordinal.asc())
                .map { p ->
                    val a = p[PagesT.alertId]!!
                    a to
                        EscalationPage(
                            p[PagesT.at]!!,
                            p[PagesT.level]!!,
                            p[PagesT.cycle]!!,
                            users[a to p[PagesT.ordinal]!!].orEmpty(),
                            p[PagesT.manual]!!,
                            p[PagesT.failed]!!,
                        )
                }.groupBy({ it.first }, { it.second })
        return rows.map { r ->
            val id = r[EscalationsT.alertId]!!
            Escalation(
                id,
                r[PoliciesT.teamId]!!,
                r[EscalationsT.policyId]!!,
                EscalationStatus.valueOf(r[EscalationsT.status]!!),
                r[EscalationsT.level]!!,
                r[EscalationsT.cycle]!!,
                r[EscalationsT.nextAt],
                pages[id].orEmpty(),
                r[EscalationsT.startedAt]!!,
                r[EscalationsT.updatedAt]!!,
                r[EscalationsT.version]!!,
            )
        }
    }

    /** The ordinal of a page is its position. */
    private fun Database.savePages(e: Escalation) {
        val failed =
            from(PagesT)
                .select(PagesT.failed)
                .where { PagesT.alertId eq e.id }
                .orderBy(PagesT.ordinal.asc())
                .map { it[PagesT.failed]!! }
        failed.zip(e.pages).withIndex().filter { (_, p) -> p.first != p.second.failed }.forEach { (n, p) ->
            update(PagesT) {
                set(PagesT.failed, p.second.failed)
                where { (PagesT.alertId eq e.id) and (PagesT.ordinal eq n) }
            }
        }
        val added = e.pages.withIndex().drop(failed.size)
        if (added.isEmpty()) return
        batchInsert(PagesT) {
            added.forEach { (n, p) ->
                item {
                    set(PagesT.alertId, e.id)
                    set(PagesT.ordinal, n)
                    set(PagesT.at, p.at)
                    set(PagesT.level, p.level)
                    set(PagesT.cycle, p.cycle)
                    set(PagesT.manual, p.manual)
                    set(PagesT.failed, p.failed)
                }
            }
        }
        val users = added.flatMap { (n, p) -> p.userIds.mapIndexed { k, u -> Triple(n, k, u) } }
        if (users.isNotEmpty()) {
            batchInsert(PageUsersT) {
                users.forEach { (n, k, u) ->
                    item {
                        set(PageUsersT.alertId, e.id)
                        set(PageUsersT.page, n)
                        set(PageUsersT.position, k)
                        set(PageUsersT.userId, u)
                    }
                }
            }
        }
    }

    override val escalations =
        object : EscalationRepository {
            override suspend fun get(id: UUID) = io { escalations { EscalationsT.alertId eq id }.firstOrNull() }

            override suspend fun save(
                escalation: Escalation,
                expectedVersion: Long?,
            ) {
                val e = escalation
                io(unique = "Escalation exists") {
                    useTransaction {
                        versioned(
                            EscalationsT,
                            EscalationsT.alertId,
                            EscalationsT.version,
                            e.id,
                            expectedVersion,
                            "The escalation changed",
                        ) {
                            set(EscalationsT.alertId, e.id)
                            set(EscalationsT.policyId, e.policyId)
                            set(EscalationsT.status, e.status.name)
                            set(EscalationsT.level, e.level)
                            set(EscalationsT.cycle, e.cycle)
                            set(EscalationsT.nextAt, e.nextAt)
                            set(EscalationsT.startedAt, e.startedAt)
                            set(EscalationsT.updatedAt, e.updatedAt)
                            set(EscalationsT.version, e.version)
                        }
                        savePages(e)
                    }
                }
            }

            override suspend fun claimDue(
                at: Instant,
                limit: Int,
                lease: Duration,
            ): List<Escalation> =
                io {
                    useTransaction {
                        val keys =
                            from(EscalationsT)
                                .select(EscalationsT.alertId)
                                .where { (EscalationsT.status eq EscalationStatus.ACTIVE.name) and (EscalationsT.nextAt lessEq at) }
                                .orderBy(EscalationsT.nextAt.asc(), EscalationsT.alertId.asc())
                                .limit(limit)
                                .locking(LockingMode.FOR_UPDATE, wait = LockingWait.SKIP_LOCKED)
                                .map { it[EscalationsT.alertId]!! }
                        if (keys.isEmpty()) return@useTransaction emptyList()
                        update(EscalationsT) {
                            set(EscalationsT.nextAt, at.plus(lease))
                            set(EscalationsT.version, EscalationsT.version + 1L)
                            where { EscalationsT.alertId inList keys }
                        }
                        escalations { EscalationsT.alertId inList keys }.sortedBy { keys.indexOf(it.id) }
                    }
                }

            override suspend fun unpaged(
                from: Instant,
                to: Instant,
            ): List<UnpagedAlert> =
                io {
                    val found =
                        from(AlertsT)
                            .leftJoin(EscalationsT, on = EscalationsT.alertId eq AlertsT.id)
                            .select(AlertsT.id, AlertsT.severity, AlertsT.firingSince)
                            .where {
                                (AlertsT.firingSince greaterEq from) and (AlertsT.firingSince lessEq to) and
                                    (EscalationsT.alertId.isNull() or (EscalationsT.startedAt less AlertsT.firingSince))
                            }.orderBy(AlertsT.firingSince.asc(), AlertsT.id.asc())
                            .map { Triple(it[AlertsT.id]!!, Severity.valueOf(it[AlertsT.severity]!!), it[AlertsT.firingSince]!!) }
                    if (found.isEmpty()) return@io emptyList()
                    val teams = teamsOf(AlertTeamsT, found.map { it.first })
                    found.map { (id, severity, since) -> UnpagedAlert(id, severity, teams[id].orEmpty(), since) }
                }
        }

    // ---- runbooks ----

    private fun Database.runbooks(where: () -> ColumnDeclaring<Boolean>): List<Runbook> {
        val rows =
            from(RunbooksT)
                .select()
                .where(where)
                .orderBy(RunbooksT.createdAt.asc(), RunbooksT.id.asc())
                .rows(RunbooksT.columns)
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[RunbooksT.id]!! }
        val labels =
            from(RunbookMatchLabelsT)
                .select()
                .where { RunbookMatchLabelsT.runbookId inList keys }
                .map {
                    it[RunbookMatchLabelsT.runbookId]!! to (it[RunbookMatchLabelsT.key]!! to it[RunbookMatchLabelsT.value]!!)
                }.groupBy({ it.first }, { it.second })
        val tools =
            from(RunbookToolsT)
                .select()
                .where { RunbookToolsT.runbookId inList keys }
                .orderBy(RunbookToolsT.ordinal.asc())
                .map { it[RunbookToolsT.runbookId]!! to it[RunbookToolsT.tool]!! }
                .groupBy({ it.first }, { it.second })
        val teams = teamsOf(RunbookTeamsT, keys)
        val actors =
            actors(
                rows.flatMap {
                    listOf(
                        it[RunbooksT.approvedBy],
                        it[RunbooksT.revokedBy],
                        it[RunbooksT.createdBy],
                    )
                },
            )
        return rows.map { r ->
            val id = r[RunbooksT.id]!!
            Runbook(
                id,
                teams[id].orEmpty(),
                r[RunbooksT.title]!!,
                r[RunbooksT.body]!!,
                AlertMatch(r[RunbooksT.matchSource]!!, labels[id].orEmpty().toMap(), r[RunbooksT.matchFingerprint]!!),
                tools[id].orEmpty(),
                RunbookStatus.valueOf(r[RunbooksT.status]!!),
                r[RunbooksT.proposedByTeam],
                r[RunbooksT.amendedByTeam],
                r[RunbooksT.proposerApprovedBy]?.let { RunbookApproval(it, r[RunbooksT.proposerApprovedAt]!!) },
                r[RunbooksT.amenderApprovedBy]?.let { RunbookApproval(it, r[RunbooksT.amenderApprovedAt]!!) },
                r[RunbooksT.approvedBy]?.let(actors::getValue),
                r[RunbooksT.approvedAt],
                r[RunbooksT.revokedBy]?.let(actors::getValue),
                r[RunbooksT.revokedAt],
                actors.getValue(r[RunbooksT.createdBy]!!),
                r[RunbooksT.createdAt]!!,
                r[RunbooksT.updatedAt]!!,
                r[RunbooksT.version]!!,
            )
        }
    }

    private fun Database.alertDefinitions(): List<AlertDefinition> {
        val rows =
            from(
                AlertDefinitionsT,
            ).select()
                .orderBy(AlertDefinitionsT.createdAt.asc(), AlertDefinitionsT.id.asc())
                .rows(AlertDefinitionsT.columns)
        if (rows.isEmpty()) return emptyList()
        val keys = rows.map { it[AlertDefinitionsT.id]!! }
        val labels =
            from(AlertDefinitionLabelsT)
                .select()
                .where { AlertDefinitionLabelsT.definitionId inList keys }
                .map {
                    it[AlertDefinitionLabelsT.definitionId]!! to (it[AlertDefinitionLabelsT.key]!! to it[AlertDefinitionLabelsT.value]!!)
                }.groupBy({ it.first }, { it.second })
        val groupBy =
            from(AlertDefinitionGroupByT)
                .select()
                .where {
                    AlertDefinitionGroupByT.definitionId inList keys
                }.orderBy(AlertDefinitionGroupByT.ordinal.asc())
                .map { it[AlertDefinitionGroupByT.definitionId]!! to it[AlertDefinitionGroupByT.label]!! }
                .groupBy({ it.first }, { it.second })
        val teams = teamsOf(AlertDefinitionTeamsT, keys)
        return rows.map { r ->
            val id = r[AlertDefinitionsT.id]!!
            AlertDefinition(
                id,
                r[AlertDefinitionsT.name]!!,
                teams[id].orEmpty(),
                r[AlertDefinitionsT.source]!!,
                labels[id].orEmpty().toMap(),
                groupBy[id].orEmpty(),
                r[AlertDefinitionsT.createdAt]!!,
                r[AlertDefinitionsT.updatedAt]!!,
                r[AlertDefinitionsT.version]!!,
            )
        }
    }

    override val alertDefinitions =
        object : AlertDefinitionRepository {
            override suspend fun get(id: UUID) = list().firstOrNull { it.id == id }

            override suspend fun list() = io { alertDefinitions() }

            override suspend fun delete(id: UUID) {
                io { delete(AlertDefinitionsT) { it.id eq id } }
            }

            override suspend fun save(
                definition: AlertDefinition,
                expectedVersion: Long?,
            ) {
                val d = definition
                io(unique = "Alert definition exists") {
                    useTransaction {
                        versioned(
                            AlertDefinitionsT,
                            AlertDefinitionsT.id,
                            AlertDefinitionsT.version,
                            d.id,
                            expectedVersion,
                            "The alert definition changed. Reload and try again.",
                        ) {
                            set(AlertDefinitionsT.id, d.id)
                            set(AlertDefinitionsT.name, d.name)
                            set(AlertDefinitionsT.source, d.source)
                            set(AlertDefinitionsT.createdAt, d.createdAt)
                            set(AlertDefinitionsT.updatedAt, d.updatedAt)
                            set(AlertDefinitionsT.version, d.version)
                        }
                        linkTeams(AlertDefinitionTeamsT, d.id, d.teamIds)
                        delete(AlertDefinitionLabelsT) { it.definitionId eq d.id }
                        if (d.labels.isNotEmpty()) {
                            batchInsert(AlertDefinitionLabelsT) {
                                d.labels.forEach { (k, v) ->
                                    item {
                                        set(AlertDefinitionLabelsT.definitionId, d.id)
                                        set(AlertDefinitionLabelsT.key, k)
                                        set(AlertDefinitionLabelsT.value, v)
                                    }
                                }
                            }
                        }
                        delete(AlertDefinitionGroupByT) { it.definitionId eq d.id }
                        if (d.groupBy.isNotEmpty()) {
                            batchInsert(AlertDefinitionGroupByT) {
                                d.groupBy.forEachIndexed {
                                    n,
                                    l,
                                    ->
                                    item {
                                        set(AlertDefinitionGroupByT.definitionId, d.id)
                                        set(AlertDefinitionGroupByT.ordinal, n)
                                        set(AlertDefinitionGroupByT.label, l)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    override val runbooks =
        object : RunbookRepository {
            override suspend fun get(id: UUID) = io { runbooks { RunbooksT.id eq id }.firstOrNull() }

            override suspend fun byTeam(teamId: UUID) =
                io {
                    runbooks {
                        RunbooksT.id inList
                            linkedTo(RunbookTeamsT, listOf(teamId))
                    }
                }

            override suspend fun delete(id: UUID) {
                io(foreign = IN_USE) { delete(RunbooksT) { it.id eq id } }
            }

            override suspend fun save(
                runbook: Runbook,
                expectedVersion: Long?,
            ) {
                val b = runbook
                io(unique = "Runbook exists") {
                    useTransaction {
                        versioned(
                            RunbooksT,
                            RunbooksT.id,
                            RunbooksT.version,
                            b.id,
                            expectedVersion,
                            "The runbook changed. Reload and try again.",
                        ) {
                            set(RunbooksT.id, b.id)
                            set(RunbooksT.title, b.title)
                            set(RunbooksT.body, b.body)
                            set(RunbooksT.matchSource, b.match.source)
                            set(RunbooksT.matchFingerprint, b.match.fingerprint)
                            set(RunbooksT.status, b.status.name)
                            set(RunbooksT.approvedBy, b.approvedBy)
                            set(RunbooksT.approvedAt, b.approvedAt)
                            set(RunbooksT.revokedBy, b.revokedBy)
                            set(RunbooksT.revokedAt, b.revokedAt)
                            set(RunbooksT.createdBy, b.createdBy)
                            set(RunbooksT.createdAt, b.createdAt)
                            set(RunbooksT.updatedAt, b.updatedAt)
                            set(RunbooksT.version, b.version)
                            set(RunbooksT.proposedByTeam, b.proposedByTeam)
                            set(RunbooksT.amendedByTeam, b.amendedByTeam)
                            set(RunbooksT.proposerApprovedBy, b.proposerApproval?.userId)
                            set(RunbooksT.proposerApprovedAt, b.proposerApproval?.at)
                            set(RunbooksT.amenderApprovedBy, b.amenderApproval?.userId)
                            set(RunbooksT.amenderApprovedAt, b.amenderApproval?.at)
                        }
                        linkTeams(RunbookTeamsT, b.id, b.teamIds)
                        delete(RunbookMatchLabelsT) { it.runbookId eq b.id }
                        if (b.match.labels.isNotEmpty()) {
                            batchInsert(RunbookMatchLabelsT) {
                                b.match.labels.forEach { (k, v) ->
                                    item {
                                        set(RunbookMatchLabelsT.runbookId, b.id)
                                        set(RunbookMatchLabelsT.key, k)
                                        set(RunbookMatchLabelsT.value, v)
                                    }
                                }
                            }
                        }
                        delete(RunbookToolsT) { it.runbookId eq b.id }
                        if (b.allowedTools.isNotEmpty()) {
                            batchInsert(RunbookToolsT) {
                                b.allowedTools.forEachIndexed {
                                    n,
                                    t,
                                    ->
                                    item {
                                        set(RunbookToolsT.runbookId, b.id)
                                        set(RunbookToolsT.ordinal, n)
                                        set(RunbookToolsT.tool, t)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
}

private fun minute(m: Int): LocalTime = LocalTime.of(m / 60, m % 60)
