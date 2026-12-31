package mayday.shared.domain.secondary.postgres

import mayday.shared.domain.model.Actor
import org.ktorm.dsl.AssignmentsBuilder
import org.ktorm.dsl.Query
import org.ktorm.dsl.QueryRowSet
import org.ktorm.dsl.map
import org.ktorm.expression.ArgumentExpression
import org.ktorm.expression.FunctionExpression
import org.ktorm.schema.BaseTable
import org.ktorm.schema.Column
import org.ktorm.schema.SqlType
import org.ktorm.schema.VarcharSqlType
import org.ktorm.schema.boolean
import org.ktorm.schema.int
import org.ktorm.schema.long
import org.ktorm.schema.timestamp
import org.ktorm.schema.varchar
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID

object IdSqlType : SqlType<UUID>(Types.OTHER, "uuid") {
    override fun doSetParameter(
        ps: PreparedStatement,
        index: Int,
        parameter: UUID,
    ) = ps.setObject(index, parameter)

    override fun doGetResult(
        rs: ResultSet,
        index: Int,
    ): UUID? = rs.getObject(index, UUID::class.java)
}

fun BaseTable<*>.id(name: String): Column<UUID> = registerColumn(name, IdSqlType)

/** The values of one row. Ktorm moves one cursor over all rows, so a row is copied before the next is read. */
class Row(
    private val values: Map<Column<*>, Any?>,
) {
    @Suppress("UNCHECKED_CAST")
    operator fun <C : Any> get(column: Column<C>): C? = values[column] as C?
}

fun Query.rows(columns: List<Column<*>>): List<Row> = map { r -> Row(columns.associateWith { r[it] }) }

/** Tables map rows in the store, so Ktorm entity creation is never used. */
abstract class Rows(
    name: String,
) : BaseTable<Nothing>(name) {
    final override fun doCreateEntity(
        row: QueryRowSet,
        withReferences: Boolean,
    ): Nothing = throw UnsupportedOperationException()
}

/** Users and agents are references; only system and integration actors keep an id and a name. */
object ActorsT : Rows("actors") {
    val id = id("id")
    val kind = varchar("kind")
    val userId = id("user_id")
    val agentId = id("agent_id")
    val ref = varchar("ref")
    val name = varchar("name")
    val onBehalfOf = id("on_behalf_of")
}

/** The database finds the row of the actor, or adds it, in the statement that refers to it. */
@JvmName("setActor")
fun AssignmentsBuilder.set(
    column: Column<UUID>,
    actor: Actor?,
) {
    if (actor == null) return set(column, null as UUID?)
    val own = actor.takeIf { it is Actor.System || it is Actor.Integration }
    val values =
        listOf(
            ArgumentExpression(actor.kind.name, VarcharSqlType),
            ArgumentExpression((actor as? Actor.User)?.id, IdSqlType),
            ArgumentExpression((actor as? Actor.Agent)?.id, IdSqlType),
            ArgumentExpression(own?.ref, VarcharSqlType),
            ArgumentExpression(own?.name, VarcharSqlType),
            ArgumentExpression(actor.onBehalfOf, IdSqlType),
        )
    set(column, FunctionExpression("actor_id", values, IdSqlType))
}

object ProjectsT : Rows("projects") {
    val id = id("id")
    val name = varchar("name")
    val description = varchar("description")
    val createdAt = timestamp("created_at")
}

object TeamsT : Rows("teams") {
    val id = id("id")
    val alertLabel = varchar("alert_label")
    val name = varchar("name")
    val projectId = id("project_id")
    val description = varchar("description")
    val createdAt = timestamp("created_at")
}

object TeamGroupsT : Rows("team_groups") {
    val teamId = id("team_id")
    val role = varchar("role")
    val groupKey = varchar("group_key")
}

object UsersT : Rows("users") {
    val id = id("id")
    val email = varchar("email")
    val name = varchar("name")
    val orgRole = varchar("org_role")
    val externalId = varchar("external_id")
    val disabled = boolean("disabled")
    val createdAt = timestamp("created_at")
    val allowAgentAdmin = boolean("allow_agent_admin")
    val scimExternalId = varchar("scim_external_id")
}

object UserTeamsT : Rows("user_teams") {
    val userId = id("user_id")
    val teamId = id("team_id")
    val role = varchar("role")
}

object UserProjectAdminsT : Rows("user_project_admins") {
    val userId = id("user_id")
    val projectId = id("project_id")
}

object UserGroupsT : Rows("user_groups") {
    val userId = id("user_id")
    val source = varchar("source")
    val groupKey = varchar("group_key")
}

object DirectoryGroupsT : Rows("directory_groups") {
    val id = id("id")
    val displayName = varchar("display_name")
    val externalId = varchar("external_id")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
}

object AgentsT : Rows("agents") {
    val id = id("id")
    val name = varchar("name")
    val description = varchar("description")
    val kind = varchar("kind")
    val delivery = varchar("delivery")
    val endpointUrl = varchar("endpoint_url")
    val secretSealed = varchar("secret_sealed")
    val role = varchar("role")
    val enabled = boolean("enabled")
    val instructions = varchar("instructions")
    val clientId = varchar("client_id")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
}

object AgentActionsT : Rows("agent_actions") {
    val agentId = id("agent_id")
    val action = varchar("action")
}

object AgentTriggersT : Rows("agent_triggers") {
    val agentId = id("agent_id")
    val ordinal = int("ordinal")
    val event = varchar("event")
    val minSeverity = varchar("min_severity")
    val action = varchar("action")
}

object AgentTeamsT : Rows("agent_teams") {
    val agentId = id("agent_id")
    val teamId = id("team_id")
    val role = varchar("role")
}

object AgentTriggerTeamsT : Rows("agent_trigger_teams") {
    val agentId = id("agent_id")
    val ordinal = int("ordinal")
    val position = int("position")
    val teamId = id("team_id")
}

object SettingsT : Rows("settings") {
    val scope = varchar("scope")
    val projectId = id("project_id")
    val teamId = id("team_id")
    val key = varchar("key")
    val value = varchar("value")
    val enforcement = varchar("enforcement")
    val exception = boolean("exception")
    val updatedBy = id("updated_by")
    val updatedAt = timestamp("updated_at")
}

object ChangeRequestsT : Rows("change_requests") {
    val id = id("id")
    val scope = varchar("scope")
    val projectId = id("project_id")
    val teamId = id("team_id")
    val key = varchar("key")
    val proposedValue = varchar("proposed_value")
    val reason = varchar("reason")
    val status = varchar("status")
    val requestedBy = id("requested_by")
    val createdAt = timestamp("created_at")
    val decidedBy = id("decided_by")
    val decidedAt = timestamp("decided_at")
    val decisionNote = varchar("decision_note")
}

object RunbooksT : Rows("runbooks") {
    val id = id("id")
    val title = varchar("title")
    val body = varchar("body")
    val matchSource = varchar("match_source")
    val matchFingerprint = varchar("match_fingerprint")
    val status = varchar("status")
    val approvedBy = id("approved_by")
    val approvedAt = timestamp("approved_at")
    val revokedBy = id("revoked_by")
    val revokedAt = timestamp("revoked_at")
    val createdBy = id("created_by")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val version = long("version")
    val proposedByTeam = id("proposed_by_team")
    val amendedByTeam = id("amended_by_team")
    val proposerApprovedBy = id("proposer_approved_by")
    val proposerApprovedAt = timestamp("proposer_approved_at")
    val amenderApprovedBy = id("amender_approved_by")
    val amenderApprovedAt = timestamp("amender_approved_at")
}

object RunbookMatchLabelsT : Rows("runbook_match_labels") {
    val runbookId = id("runbook_id")
    val key = varchar("key")
    val value = varchar("value")
}

object RunbookToolsT : Rows("runbook_tools") {
    val runbookId = id("runbook_id")
    val ordinal = int("ordinal")
    val tool = varchar("tool")
}

object IncidentsT : Rows("incidents") {
    val id = id("id")
    val keyPrefix = varchar("key_prefix")
    val number = long("number")
    val title = varchar("title")
    val description = varchar("description")
    val severity = varchar("severity")
    val status = varchar("status")
    val commanderId = id("commander_id")
    val impactStartedAt = timestamp("impact_started_at")
    val impactEndedAt = timestamp("impact_ended_at")
    val discoveredAt = timestamp("discovered_at")
    val reportedAt = timestamp("reported_at")
    val acknowledgedAt = timestamp("acknowledged_at")
    val resolvedAt = timestamp("resolved_at")
    val postmortemRequired = boolean("postmortem_required")
    val postmortemDueAt = timestamp("postmortem_due_at")
    val resolutionNotes = varchar("resolution_notes")
    val createdBy = id("created_by")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val version = long("version")
    val search = varchar("search")
}

object IncidentTeamsT : Rows("incident_teams") {
    val incidentId = id("incident_id")
    val teamId = id("team_id")
    val ordinal = int("ordinal")
}

object IncidentLabelsT : Rows("incident_labels") {
    val incidentId = id("incident_id")
    val key = varchar("key")
    val value = varchar("value")
}

object PostmortemsT : Rows("postmortems") {
    val incidentId = id("incident_id")
    val status = varchar("status")
    val summary = varchar("summary")
    val impact = varchar("impact")
    val rootCause = varchar("root_cause")
    val detection = varchar("detection")
    val resolution = varchar("resolution")
    val lessons = varchar("lessons")
    val updatedBy = id("updated_by")
    val updatedAt = timestamp("updated_at")
}

object ActionItemsT : Rows("postmortem_action_items") {
    val incidentId = id("incident_id")
    val ordinal = int("ordinal")
    val text = varchar("text")
    val owner = varchar("owner")
    val done = boolean("done")
}

object ActivityT : Rows("activity") {
    val id = id("id")
    val subjectType = varchar("subject_type")
    val subjectId = id("subject_id")
    val at = timestamp("at")
    val kind = varchar("kind")
    val actor = id("actor")
    val text = varchar("text")
}

object ActivityDataT : Rows("activity_data") {
    val entryId = id("entry_id")
    val key = varchar("key")
    val value = varchar("value")
}

object AlertsT : Rows("alerts") {
    val id = id("id")
    val fingerprint = varchar("fingerprint")
    val source = varchar("source")
    val title = varchar("title")
    val description = varchar("description")
    val severity = varchar("severity")
    val status = varchar("status")
    val teamKey = varchar("team_key")
    val externalUrl = varchar("external_url")
    val runbookUrl = varchar("runbook_url")
    val incidentId = id("incident_id")
    val firstSeenAt = timestamp("first_seen_at")
    val lastSeenAt = timestamp("last_seen_at")
    val firingSince = timestamp("firing_since")
    val count = long("count")
    val acknowledgedBy = id("acknowledged_by")
    val resolvedAt = timestamp("resolved_at")
    val resolvedBy = id("resolved_by")
    val resolvedUnderRunbook = id("resolved_under_runbook")
    val version = long("version")
}

object AlertLabelsT : Rows("alert_labels") {
    val alertId = id("alert_id")
    val key = varchar("key")
    val value = varchar("value")
}

object RunsT : Rows("agent_runs") {
    val id = id("id")
    val agentId = id("agent_id")
    val action = varchar("action")
    val subjectKind = varchar("subject_kind")
    val subjectIncidentId = id("subject_incident_id")
    val subjectAlertId = id("subject_alert_id")
    val status = varchar("status")
    val trigger = varchar("trigger")
    val requestedBy = id("requested_by")
    val onBehalfOf = id("on_behalf_of")
    val prompt = varchar("prompt")
    val output = varchar("output")
    val error = varchar("error")
    val createdAt = timestamp("created_at")
    val startedAt = timestamp("started_at")
    val lastReportAt = timestamp("last_report_at")
    val finishedAt = timestamp("finished_at")
    val traceId = varchar("trace_id")
    val requiresApproval = boolean("requires_approval")
    val approvedBy = id("approved_by")
    val approvedAt = timestamp("approved_at")
    val alertId = id("alert_id")
    val runbookId = id("runbook_id")
    val raisedAt = timestamp("raised_at")
    val delegationId = varchar("delegation_id")
    val delegatedTokenSealed = varchar("delegated_token_sealed")
    val version = long("version")
}

object McpServersT : Rows("mcp_servers") {
    val id = id("id")
    val name = varchar("name")
    val url = varchar("url")
    val headerName = varchar("header_name")
    val credentialSealed = varchar("credential_sealed")
    val enabled = boolean("enabled")
    val createdAt = timestamp("created_at")
    val useAgentIdentity = boolean("use_agent_identity")
}

object McpServerToolsT : Rows("mcp_server_tools") {
    val serverId = id("server_id")
    val ordinal = int("ordinal")
    val tool = varchar("tool")
}

object LlmConfigT : Rows("llm_config") {
    val id = boolean("id")
    val provider = varchar("provider")
    val model = varchar("model")
    val apiKeySealed = varchar("api_key_sealed")
    val baseUrl = varchar("base_url")
    val effort = varchar("effort")
    val enabled = boolean("enabled")
    val authStyle = varchar("auth_style")
    val credential = varchar("credential")
    val tokenUrl = varchar("token_url")
    val issuer = varchar("issuer")
    val grant = varchar("grant_type")
    val clientAuth = varchar("client_auth")
    val clientId = varchar("client_id")
    val clientSecretSealed = varchar("client_secret_sealed")
    val assertionFile = varchar("assertion_file")
    val tokenFile = varchar("token_file")
    val scope = varchar("scope")
}

object LlmConfigParamsT : Rows("llm_config_params") {
    val configId = boolean("config_id")
    val kind = varchar("kind")
    val key = varchar("key")
    val value = varchar("value")
}

object SchedulesT : Rows("schedules") {
    val id = id("id")
    val name = varchar("name")
    val timeZone = varchar("time_zone")
    val description = varchar("description")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val version = long("version")
}

object RotationsT : Rows("schedule_rotations") {
    val scheduleId = id("schedule_id")
    val ordinal = int("ordinal")
    val name = varchar("name")
    val startsAt = timestamp("starts_at")
    val periodLength = int("period_length")
    val periodUnit = varchar("period_unit")
}

object ParticipantsT : Rows("schedule_participants") {
    val scheduleId = id("schedule_id")
    val rotation = int("rotation")
    val ordinal = int("ordinal")
    val userId = id("user_id")
}

/** A daily window of a rotation, in minutes of the day. */
object RotationWindowsT : Rows("schedule_rotation_windows") {
    val scheduleId = id("schedule_id")
    val rotation = int("rotation")
    val ordinal = int("ordinal")
    val startMinute = int("start_minute")
    val endMinute = int("end_minute")
}

object OverridesT : Rows("schedule_overrides") {
    val id = id("id")
    val scheduleId = id("schedule_id")
    val userId = id("user_id")
    val startsAt = timestamp("starts_at")
    val endsAt = timestamp("ends_at")
    val reason = varchar("reason")
    val createdBy = id("created_by")
    val createdAt = timestamp("created_at")
}

object PoliciesT : Rows("escalation_policies") {
    val id = id("id")
    val teamId = id("team_id")
    val name = varchar("name")
    val description = varchar("description")
    val repeat = int("repeat")
    val teamDefault = boolean("team_default")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val version = long("version")
}

object LevelsT : Rows("escalation_levels") {
    val policyId = id("policy_id")
    val ordinal = int("ordinal")
    val delayMinutes = int("delay_minutes")
}

object TargetsT : Rows("escalation_targets") {
    val policyId = id("policy_id")
    val level = int("level")
    val ordinal = int("ordinal")
    val userId = id("user_id")
    val scheduleId = id("schedule_id")
}

object EscalationsT : Rows("escalations") {
    val alertId = id("alert_id")
    val policyId = id("policy_id")
    val status = varchar("status")
    val level = int("level")
    val cycle = int("cycle")
    val nextAt = timestamp("next_at")
    val startedAt = timestamp("started_at")
    val updatedAt = timestamp("updated_at")
    val version = long("version")
}

object PagesT : Rows("escalation_pages") {
    val alertId = id("alert_id")
    val ordinal = int("ordinal")
    val at = timestamp("at")
    val level = int("level")
    val cycle = int("cycle")
    val manual = boolean("manual")
    val failed = boolean("failed")
}

object PageUsersT : Rows("escalation_page_users") {
    val alertId = id("alert_id")
    val page = int("page")
    val position = int("position")
    val userId = id("user_id")
}

/** The ordered teams of an alert, a runbook or a schedule. */
abstract class TeamLinksT(
    name: String,
    owner: String,
) : Rows(name) {
    val ownerId = id(owner)
    val teamId = id("team_id")
    val ordinal = int("ordinal")
}

object AlertTeamsT : TeamLinksT("alert_teams", "alert_id")

object RunbookTeamsT : TeamLinksT("runbook_teams", "runbook_id")

object ScheduleTeamsT : TeamLinksT("schedule_teams", "schedule_id")

object AlertDefinitionTeamsT : TeamLinksT("alert_definition_teams", "definition_id")

object AlertDefinitionsT : Rows("alert_definitions") {
    val id = id("id")
    val name = varchar("name")
    val source = varchar("source")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val version = long("version")
}

object AlertDefinitionLabelsT : Rows("alert_definition_labels") {
    val definitionId = id("definition_id")
    val key = varchar("key")
    val value = varchar("value")
}

object AlertDefinitionGroupByT : Rows("alert_definition_group_by") {
    val definitionId = id("definition_id")
    val ordinal = int("ordinal")
    val label = varchar("label")
}
