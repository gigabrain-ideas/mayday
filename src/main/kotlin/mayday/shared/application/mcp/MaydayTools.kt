package mayday.shared.application.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.ToolPolicy
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.model.SubjectType
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.ActionItemInput
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.PostmortemInput
import mayday.incidents.domain.model.PostmortemStatus
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.OrganizationQueries
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.primary.Policy
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.RunbookInput
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.toActivityJson
import mayday.shared.infrastructure.json.toJson
import org.springframework.context.annotation.Lazy
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** Schema helpers for tool definitions. */
object S {
    fun str(
        desc: String,
        enum: List<String>? = null,
    ) = buildJsonObject {
        put("type", "string")
        put("description", desc)
        if (enum != null) putJsonArray("enum") { enum.forEach { add(JsonPrimitive(it)) } }
    }

    fun int(desc: String) =
        buildJsonObject {
            put("type", "integer")
            put("description", desc)
        }

    fun bool(desc: String) =
        buildJsonObject {
            put("type", "boolean")
            put("description", desc)
        }

    fun arr(
        desc: String,
        items: JsonObject,
    ) = buildJsonObject {
        put("type", "array")
        put("description", desc)
        put("items", items)
    }

    fun obj(
        required: List<String> = emptyList(),
        vararg props: Pair<String, JsonObject>,
    ) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
        put("additionalProperties", false)
    }
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull

private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.strList(k: String): List<String>? = (this[k] as? JsonArray)?.map { it.text(k) }

private fun JsonObject.strMap(k: String): Map<String, String> = (this[k] as? JsonObject)?.mapValues { it.value.text(k) }.orEmpty()

private fun JsonElement.text(k: String) = (this as? JsonPrimitive)?.content ?: throw Invalid("'$k' must hold only text values")

private fun JsonObject.req(k: String) = str(k)?.takeIf { it.isNotBlank() } ?: throw Invalid("'$k' is required")

private fun JsonObject.id(k: String) = Ids.of(req(k), "id in '$k'")

private fun JsonObject.idOrNull(k: String) = Ids.ofOrNull(str(k), "id in '$k'")

private fun JsonObject.ids(k: String) = strList(k)?.let { Ids.of(it, "id in '$k'") }

private fun JsonObject.instant(k: String) =
    str(k)?.let {
        runCatching { Instant.parse(it) }.getOrElse { throw Invalid("'$k' must be an ISO-8601 time") }
    }

private inline fun <reified E : Enum<E>> JsonObject.enum(k: String): E? =
    str(k)?.let { v ->
        enumValues<E>().firstOrNull { it.name.equals(v, true) } ?: throw Invalid("'$k' has an unknown value '$v'")
    }

/**
 * Mayday's own MCP tools: a primary adapter that turns tool calls into calls of the primary ports. The MCP server exposes
 * them to external agents; the built-in agent calls the same tools in process. Every call runs with the caller's principal,
 * and [ToolPolicy] decides which tools a caller calls.
 */
@Component
@Order(1)
class MaydayTools(
    private val incidents: Incidents,
    private val alerts: Alerts,
    private val directory: Organization,
    private val organization: OrganizationQueries,
    private val policy: Policy,
    private val identity: Identity,
    @Lazy private val agents: AgentRuns,
    private val onCall: OnCallSchedules,
    private val runbooks: Runbooks,
    private val incidentQueries: IncidentQueries,
    private val alertQueries: AlertQueries,
    private val scheduleQueries: ScheduleQueries,
    private val runbookQueries: RunbookQueries,
    private val toolPolicy: ToolPolicy,
    private val history: History,
) : ToolCatalog {
    private class Tool(
        val spec: ToolSpec,
        val handler: suspend (Principal, JsonObject, Gate) -> JsonElement,
    )

    private inner class Gate(
        val internal: Boolean,
    ) {
        suspend fun write(
            teamIds: List<UUID>,
            requested: List<UUID> = emptyList(),
        ) = toolPolicy.requireWrite(teamIds, internal, requested)

        suspend fun setting(
            scope: Scope,
            scopeId: UUID?,
        ) = toolPolicy.requireSettingWrite(scope, scopeId, internal)

        suspend fun incident(ref: String) = incidentQueries.byRef(ref).also { write(it.teamIds) }

        suspend fun alert(id: UUID) = alertQueries.get(id).also { write(it.teamIds) }
    }

    private val sevs = Severity.entries.map { it.name }
    private val list =
        listOf(
            Tool(
                ToolSpec(
                    "list_incidents",
                    "List incidents, newest first. Filter by status, severity, team or text.",
                    S.obj(
                        emptyList(),
                        "status" to S.str("Incident status", IncidentStatus.entries.map { it.name }),
                        "severity" to S.str("Severity", sevs),
                        "team" to S.str("Team id"),
                        "query" to S.str("Text to search in key and title"),
                        "open_only" to S.bool("Only open incidents"),
                        "limit" to S.int("Maximum number of results, 1-200"),
                    ),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                val f =
                    IncidentFilter(
                        a.enum<IncidentStatus>("status")?.let { setOf(it) } ?: emptySet(),
                        a.enum<Severity>("severity")?.let { setOf(it) } ?: emptySet(),
                        setOfNotNull(a.idOrNull("team")),
                        a.str("query"),
                        openOnly = a.bool("open_only") == true,
                    )
                JSON.encodeToJsonElement(incidentQueries.list(f, null, a.int("limit") ?: 25).items.map { summary(it) })
            },
            Tool(
                ToolSpec(
                    "get_incident",
                    "Get one incident with its timeline and postmortem.",
                    S.obj(listOf("ref"), "ref" to S.str("Incident key (INC-42), number or id")),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                val inc = incidentQueries.byRef(a.req("ref"))
                buildJsonObject {
                    put("incident", JSON.encodeToJsonElement(inc.toJson()))
                    put("timeline", JSON.encodeToJsonElement(history.list(Subject.incident(inc.id)).takeLast(300).map { it.toJson() }))
                }
            },
            Tool(
                ToolSpec(
                    "list_alerts",
                    "List alerts, newest first.",
                    S.obj(
                        emptyList(),
                        "status" to S.str("Alert status", AlertStatus.entries.map { it.name }),
                        "severity" to S.str("Severity", sevs),
                        "team" to S.str("Team id"),
                        "query" to S.str("Text to search in the title"),
                        "limit" to S.int("Maximum number of results, 1-200"),
                    ),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                val f =
                    AlertFilter(
                        a.enum<AlertStatus>("status")?.let { setOf(it) } ?: emptySet(),
                        a.enum<Severity>("severity")?.let { setOf(it) } ?: emptySet(),
                        setOfNotNull(a.idOrNull("team")),
                        a.str("query"),
                    )
                JSON.encodeToJsonElement(alertQueries.list(f, null, a.int("limit") ?: 25).items.map { it.toJson() })
            },
            Tool(
                ToolSpec(
                    "get_alert",
                    "Get one alert with its history.",
                    S.obj(listOf("id"), "id" to S.str("Alert id")),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                val alert = alertQueries.get(a.id("id"))
                buildJsonObject {
                    put("alert", JSON.encodeToJsonElement(alert.toJson()))
                    put(
                        "history",
                        JSON.encodeToJsonElement(history.list(Subject.alert(alert.id)).takeLast(300).map { it.toActivityJson() }),
                    )
                }
            },
            Tool(
                ToolSpec(
                    "report_activity",
                    "Add what you did to the history of an alert or an incident: a tool call, code you ran, your analysis, or a runbook step.",
                    S.obj(
                        listOf("subject", "id", "kind", "text"),
                        "subject" to S.str("What the entry is about", SubjectType.entries.map { it.name }),
                        "id" to S.str("Alert id, or incident key, number or id"),
                        "kind" to S.str("Kind of entry", ActivityKind.REPORTED.map { it.name }),
                        "text" to S.str("What you did and what you found"),
                        "data" to
                            buildJsonObject {
                                put("type", "object")
                                put("description", "Facts as key and value, for example the tool name or the exit code")
                                putJsonObject("additionalProperties") { put("type", "string") }
                            },
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val type = a.enum<SubjectType>("subject") ?: throw Invalid("subject must be ALERT or INCIDENT")
                val kind = a.enum<ActivityKind>("kind") ?: throw Invalid("kind is required")
                val id = if (type == SubjectType.ALERT) g.alert(a.id("id")).id else g.incident(a.req("id")).id
                val data = a.strMap("data")
                JSON.encodeToJsonElement(history.report(Subject(type, id), kind, a.req("text"), data).toActivityJson())
            },
            Tool(ToolSpec("list_teams", "List teams and projects.", S.obj(), access = ToolAccess.READ)) { p, _, _ ->
                buildJsonObject {
                    put("teams", JSON.encodeToJsonElement(organization.teams().map { it.toJson() }))
                    put("projects", JSON.encodeToJsonElement(organization.projects().map { it.toJson() }))
                }
            },
            Tool(
                ToolSpec(
                    "get_on_call",
                    "Get who is on call now (or at a given time) for each schedule of the teams.",
                    S.obj(
                        emptyList(),
                        "teams" to S.arr("Team ids. Empty means all teams.", S.str("Team")),
                        "at" to S.str("ISO-8601 time. Default: now"),
                    ),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                JSON.encodeToJsonElement(onCall.onCall(a.ids("teams").orEmpty(), a.instant("at")).map { it.toJson() })
            },
            Tool(
                ToolSpec(
                    "add_schedule_override",
                    "Put a person on call for a schedule for a period. Team members can add only themselves; team owners can add any team member.",
                    S.obj(
                        listOf("schedule_id", "user_id", "starts_at", "ends_at"),
                        "schedule_id" to S.str("Schedule id"),
                        "user_id" to S.str("User id of the person who covers"),
                        "starts_at" to S.str("ISO-8601 start"),
                        "ends_at" to S.str("ISO-8601 end"),
                        "reason" to S.str("Why, for example 'Ana is sick'"),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val schedule = scheduleQueries.schedule(a.id("schedule_id"))
                g.write(schedule.teamIds)
                JSON.encodeToJsonElement(
                    onCall
                        .createOverride(
                            OverrideInput(
                                schedule.id,
                                a.id("user_id"),
                                a.instant("starts_at") ?: throw Invalid("'starts_at' is required"),
                                a.instant("ends_at") ?: throw Invalid("'ends_at' is required"),
                                a.str("reason").orEmpty(),
                            ),
                        ).toJson(),
                )
            },
            Tool(
                ToolSpec(
                    "get_settings",
                    "Get the effective settings of a team, or of the organization when no team is given.",
                    S.obj(emptyList(), "team" to S.str("Team id")),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                val r =
                    a.idOrNull("team")?.let { policy.effectiveAt(Scope.TEAM, it) } ?: policy.effectiveAt(Scope.ORG, null)
                JSON.encodeToJsonElement(r.map { it.toJson() })
            },
            Tool(
                ToolSpec(
                    "create_incident",
                    "Declare a new incident.",
                    S.obj(
                        listOf("title", "severity", "teams"),
                        "title" to S.str("Short title"),
                        "description" to S.str("What is happening"),
                        "severity" to S.str("Severity", sevs),
                        "teams" to S.arr("Responder team ids", S.str("Team")),
                        "impact_started_at" to S.str("ISO-8601 time when impact started"),
                    ),
                    access = ToolAccess.WRITE,
                    opensIncident = true,
                ),
            ) { p, a, g ->
                val teams = a.ids("teams")?.map { directory.team(it).id } ?: throw Invalid("'teams' is required")
                g.write(teams)
                val inc =
                    incidents.declare(
                        NewIncident(
                            a.req("title"),
                            a.str("description").orEmpty(),
                            a.enum<Severity>("severity") ?: throw Invalid("'severity' is required"),
                            teams,
                            impactStartedAt = a.instant("impact_started_at"),
                        ),
                    )
                summary(inc)
            },
            Tool(
                ToolSpec(
                    "update_incident",
                    "Change status, severity, title, description, teams or impact times of an incident.",
                    S.obj(
                        listOf("ref"),
                        "ref" to S.str("Incident key, number or id"),
                        "status" to S.str("New status", IncidentStatus.entries.map { it.name }),
                        "severity" to S.str("New severity", sevs),
                        "title" to S.str("New title"),
                        "description" to S.str("New description"),
                        "teams" to S.arr("Responder team ids", S.str("Team")),
                        "impact_started_at" to S.str("ISO-8601"),
                        "impact_ended_at" to S.str("ISO-8601"),
                        "discovered_at" to S.str("ISO-8601"),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val inc = incidentQueries.byRef(a.req("ref"))
                val teams = a.ids("teams")?.map { directory.team(it).id }
                g.write(inc.teamIds, teams.orEmpty())
                val updated =
                    incidents.update(
                        inc.id,
                        IncidentPatch(
                            title = a.str("title"),
                            description = a.str("description"),
                            severity = a.enum<Severity>("severity"),
                            status = a.enum<IncidentStatus>("status"),
                            teamIds = teams,
                            impactStartedAt = a.instant("impact_started_at"),
                            impactEndedAt = a.instant("impact_ended_at"),
                            discoveredAt = a.instant("discovered_at"),
                        ),
                    )
                summary(updated)
            },
            Tool(
                ToolSpec(
                    "add_timeline_entry",
                    "Add an entry to the timeline of an incident.",
                    S.obj(
                        listOf("ref", "text"),
                        "ref" to S.str("Incident key, number or id"),
                        "text" to S.str("What happened, in one or two sentences"),
                        "at" to S.str("ISO-8601 time of the event. Default is now."),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val inc = g.incident(a.req("ref"))
                JSON.encodeToJsonElement(incidents.addEntry(inc.id, a.req("text"), at = a.instant("at")).toJson())
            },
            Tool(
                ToolSpec(
                    "set_postmortem",
                    "Create the postmortem of an incident or replace its text.",
                    S.obj(
                        listOf("ref", "summary"),
                        "ref" to S.str("Incident key, number or id"),
                        "summary" to S.str("Summary"),
                        "impact" to S.str("Customer and business impact"),
                        "rootCause" to S.str("Root cause and contributing factors"),
                        "detection" to S.str("How the incident was detected"),
                        "resolution" to S.str("How the incident was resolved"),
                        "lessons" to S.str("What went well, what went wrong, where we got lucky"),
                        "actionItems" to
                            S.arr(
                                "Follow-up actions",
                                S.obj(
                                    listOf("text"),
                                    "text" to S.str("Action"),
                                    "owner" to S.str("Owner"),
                                    "done" to S.bool("Finished. Default: the state of the current action with the same text and owner."),
                                ),
                            ),
                        "status" to S.str("Postmortem status. Default: the current status.", PostmortemStatus.entries.map { it.name }),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val inc = g.incident(a.req("ref"))
                val items =
                    (a["actionItems"] as? JsonArray)
                        ?.map { it as? JsonObject ?: throw Invalid("'actionItems' must hold only objects") }
                        ?.map { ActionItemInput(it.req("text"), it.str("owner").orEmpty(), it.bool("done")) }
                        ?: emptyList()
                val pm =
                    PostmortemInput(
                        status = a.enum<PostmortemStatus>("status"),
                        summary = a.req("summary"),
                        impact = a.str("impact").orEmpty(),
                        rootCause = a.str("rootCause").orEmpty(),
                        detection = a.str("detection").orEmpty(),
                        resolution = a.str("resolution").orEmpty(),
                        lessons = a.str("lessons").orEmpty(),
                        actionItems = items,
                    )
                summary(incidents.savePostmortem(inc.id, pm))
            },
            Tool(
                ToolSpec(
                    "save_resolution",
                    "Write how the issue was solved.",
                    S.obj(listOf("ref", "notes"), "ref" to S.str("Incident key, number or id"), "notes" to S.str("Resolution notes")),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val inc = g.incident(a.req("ref"))
                summary(incidents.saveResolution(inc.id, a.req("notes")))
            },
            Tool(
                ToolSpec(
                    "send_alert",
                    "Send an alert signal to Mayday.",
                    S.obj(
                        listOf("title", "team"),
                        "title" to S.str("Alert title"),
                        "team" to S.str("Team id"),
                        "severity" to S.str("Severity", sevs),
                        "description" to S.str("Details"),
                        "fingerprint" to S.str("Deduplication key"),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val team = directory.team(a.id("team"))
                g.write(listOf(team.id))
                JSON.encodeToJsonElement(
                    alerts
                        .ingest(
                            AlertSignal(
                                a.req("title"),
                                a.enum<Severity>("severity") ?: AlertSignal.DEFAULT_SEVERITY,
                                teamIds = listOf(team.id),
                                source = "mcp:${p.actor.name}",
                                fingerprint = a.str("fingerprint"),
                                description = a.str("description").orEmpty(),
                            ),
                        ).toJson(),
                )
            },
            Tool(
                ToolSpec(
                    "acknowledge_alert",
                    "Acknowledge an alert.",
                    S.obj(listOf("id"), "id" to S.str("Alert id")),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                JSON.encodeToJsonElement(alerts.acknowledge(g.alert(a.id("id")).id).toJson())
            },
            Tool(
                ToolSpec(
                    "resolve_alert",
                    "Resolve an alert.",
                    S.obj(
                        listOf("id"),
                        "id" to S.str("Alert id"),
                        "note" to S.str("Why it is resolved"),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                JSON.encodeToJsonElement(alerts.resolve(g.alert(a.id("id")).id, a.str("note").orEmpty()).toJson())
            },
            Tool(
                ToolSpec(
                    "add_alert_update",
                    "Add an update to an alert.",
                    S.obj(
                        listOf("id", "text"),
                        "id" to S.str("Alert id"),
                        "text" to S.str("Update"),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                JSON.encodeToJsonElement(alerts.addUpdate(g.alert(a.id("id")).id, a.req("text")).toJson())
            },
            Tool(
                ToolSpec(
                    "list_runbooks",
                    "List the runbooks of a team: drafts and runbooks that a person approved for agentic use on a type of alert.",
                    S.obj(listOf("team"), "team" to S.str("Team id")),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                JSON.encodeToJsonElement(runbookQueries.list(a.id("team")).map { it.toJson() })
            },
            Tool(
                ToolSpec(
                    "get_runbook",
                    "Get one runbook with its procedure, the alerts it covers, the allowed tools and its approval.",
                    S.obj(listOf("id"), "id" to S.str("Runbook id")),
                    access = ToolAccess.READ,
                ),
            ) { p, a, _ ->
                JSON.encodeToJsonElement(runbookQueries.get(a.id("id")).toJson())
            },
            Tool(
                ToolSpec(
                    "draft_runbook",
                    "Create a runbook draft, or change a runbook. A change makes it a draft again: an admin of the proposing team and a member of the team that last amended it approve it before agents follow it.",
                    S.obj(
                        listOf("title", "body"),
                        "id" to S.str("Runbook id. Empty creates a new draft."),
                        "team" to S.str("Team id. Required for a new draft."),
                        "title" to S.str("Title"),
                        "body" to S.str("Procedure in Markdown, ASD-STE100: Symptoms, Checks, Procedure, Verification, Escalation"),
                        "source" to S.str("Alert source that the runbook covers, for example prometheus"),
                        "labels" to
                            buildJsonObject {
                                put("type", "object")
                                put("description", "Alert labels that must all be equal")
                                putJsonObject("additionalProperties") { put("type", "string") }
                            },
                        "fingerprint" to S.str("Alert fingerprint pattern. * matches any text."),
                        "allowed_tools" to
                            S.arr(
                                "Write tools that an agent can call when it follows the runbook. resolve_alert lets it resolve the alert.",
                                S.str("Tool name"),
                            ),
                        "version" to S.int("Version that you read, for a change"),
                        "proposing_team" to
                            S.str(
                                "Team id of a runbook team that you belong to. Empty: your first runbook team, " +
                                    "and for an approved runbook the first runbook team that you lead.",
                            ),
                    ),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                val labels = a.strMap("labels")
                val match = AlertMatch(a.str("source").orEmpty(), labels, a.str("fingerprint").orEmpty())
                val id = a.idOrNull("id")
                val rb =
                    if (id == null) {
                        val team = directory.team(a.id("team"))
                        g.write(listOf(team.id))
                        runbooks.create(
                            RunbookInput(
                                listOf(team.id),
                                a.req("title"),
                                a.req("body"),
                                match,
                                a.strList("allowed_tools").orEmpty(),
                                a.idOrNull("proposing_team"),
                            ),
                        )
                    } else {
                        g.write(runbookQueries.get(id).teamIds)
                        runbooks.update(
                            id,
                            RunbookInput(
                                title = a.req("title"),
                                body = a.req("body"),
                                match = match,
                                allowedTools = a.strList("allowed_tools").orEmpty(),
                                proposingTeam = a.idOrNull("proposing_team"),
                            ),
                            a.int("version")?.toLong(),
                        )
                    }
                JSON.encodeToJsonElement(rb.toJson())
            },
            Tool(
                ToolSpec(
                    "approve_runbook",
                    "Approve a runbook for agentic use. A text needs an admin of the proposing team and a member of the team that last amended it. Only a person can approve. Give the version that you read.",
                    S.obj(listOf("id", "version"), "id" to S.str("Runbook id"), "version" to S.int("Version that you read")),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                g.write(runbookQueries.get(a.id("id")).teamIds)
                JSON.encodeToJsonElement(
                    runbooks.approve(a.id("id"), a.int("version")?.toLong() ?: throw Invalid("'version' is required")).toJson(),
                )
            },
            Tool(
                ToolSpec(
                    "revoke_runbook",
                    "Team owners: stop the agentic use of a runbook. Agents that follow it then raise their alerts to a person.",
                    S.obj(listOf("id"), "id" to S.str("Runbook id")),
                    access = ToolAccess.WRITE,
                ),
            ) { p, a, g ->
                g.write(runbookQueries.get(a.id("id")).teamIds)
                JSON.encodeToJsonElement(runbooks.revoke(a.id("id")).toJson())
            },
            Tool(
                ToolSpec(
                    "claim_agent_runs",
                    "For pull agents: claim queued runs for the calling agent identity.",
                    S.obj(emptyList(), "limit" to S.int("Maximum runs, 1-50")),
                    access = ToolAccess.WRITE,
                    agentOnly = true,
                ),
            ) { p, a, _ ->
                JSON.encodeToJsonElement(agents.claim(a.int("limit")).map { it.toJson() })
            },
            Tool(
                ToolSpec(
                    "report_agent_run",
                    "For agents: report progress or the result of a run.",
                    S.obj(
                        listOf("run_id", "state"),
                        "run_id" to S.str("Run id"),
                        "state" to S.str("Progress or final state", listOf("progress", "succeeded", "failed")),
                        "text" to S.str("Progress note, final report or error"),
                    ),
                    access = ToolAccess.WRITE,
                    agentOnly = true,
                ),
            ) { p, a, _ ->
                val id = a.id("run_id")
                val text = a.str("text").orEmpty()
                val r =
                    when (a.req("state")) {
                        "progress" -> agents.progress(id, text)
                        "succeeded" -> agents.complete(id, true, text, "")
                        "failed" -> agents.complete(id, false, "", text)
                        else -> throw Invalid("Unknown state")
                    }
                JSON.encodeToJsonElement(r.toJson())
            },
            Tool(
                ToolSpec(
                    "set_setting",
                    "Administrators: set a setting at organization, project or team level.",
                    S.obj(
                        listOf("scope", "key", "value"),
                        "scope" to S.str("Level", Scope.entries.map { it.name }),
                        "scope_id" to S.str("Project or team id. Not used for ORG."),
                        "key" to S.str("Setting key"),
                        "value" to S.str("New value"),
                        "enforcement" to S.str("Enforcement for lower levels", Enforcement.entries.map { it.name }),
                    ),
                    access = ToolAccess.WRITE,
                    admin = true,
                ),
            ) { p, a, g ->
                val scope = a.enum<Scope>("scope") ?: throw Invalid("'scope' is required")
                val scopeId = if (scope == Scope.ORG) null else a.id("scope_id")
                g.setting(scope, scopeId)
                JSON.encodeToJsonElement(
                    policy
                        .set(
                            scope,
                            scopeId,
                            a.req("key"),
                            a.req("value"),
                            a.enum<Enforcement>("enforcement") ?: Enforcement.NONE,
                        ).toJson(),
                )
            },
            Tool(
                ToolSpec(
                    "list_users",
                    "Administrators: list users and their roles.",
                    S.obj(emptyList(), "query" to S.str("Name or email"), "limit" to S.int("1-200")),
                    access = ToolAccess.READ,
                    admin = true,
                ),
            ) { p, a, _ ->
                JSON.encodeToJsonElement(identity.list(a.str("query"), null, a.int("limit") ?: 50).items.map { it.toJson() })
            },
            Tool(
                ToolSpec(
                    "set_user_role",
                    "Administrators: change the organization role of a user.",
                    S.obj(
                        listOf("user_id", "role"),
                        "user_id" to S.str("User id"),
                        "role" to S.str("Role", OrgRole.entries.map { it.name }),
                    ),
                    access = ToolAccess.WRITE,
                    admin = true,
                ),
            ) { p, a, g ->
                val role = a.enum<OrgRole>("role") ?: throw Invalid("'role' is required")
                g.write(emptyList())
                JSON.encodeToJsonElement(identity.updateUser(a.id("user_id"), role = role).toJson())
            },
        )

    private val specs = list.map { it.spec }
    private val byName = list.associateBy { it.spec.name }

    private fun summary(i: Incident) =
        buildJsonObject {
            put("key", i.key)
            put("id", i.id.toString())
            put("title", i.title)
            put("severity", i.severity.name)
            put("status", i.status.name)
            put("teamIds", JSON.encodeToJsonElement(i.teamIds.map { it.toString() }))
            put("reportedAt", i.reportedAt.toString())
            i.resolvedAt?.let { put("resolvedAt", it.toString()) }
        }

    override suspend fun tools(
        principal: Principal,
        internal: Boolean,
    ): List<ToolSpec> = specs

    override suspend fun call(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
    ): ToolOutcome {
        val tool = byName[name] ?: return ToolOutcome("Unknown tool '$name'", true, "not_found")
        return try {
            toolPolicy.requireCall(principal, tool.spec, internal)
            val r = asCaller(principal) { tool.handler(principal, args, Gate(internal)) }
            ToolOutcome(JSON.encodeToString(JsonElement.serializer(), r))
        } catch (e: DomainException) {
            ToolOutcome("${e.code}: ${e.message}", true, e.code)
        }
    }
}
