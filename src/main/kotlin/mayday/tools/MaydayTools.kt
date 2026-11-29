package mayday.tools

import org.springframework.stereotype.Service
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.agents.AgentService
import mayday.agents.ToolCatalog
import mayday.agents.ToolOutcome
import mayday.agents.ToolSpec
import mayday.alerting.AlertFilter
import mayday.alerting.AlertService
import mayday.alerting.AlertSignal
import mayday.alerting.AlertStatus
import mayday.directory.ports.primary.Directory
import mayday.identity.Access
import mayday.identity.IdentityService
import mayday.identity.OrgRole
import mayday.identity.Principal
import mayday.incidents.ActionItem
import mayday.incidents.IncidentFilter
import mayday.incidents.IncidentPatch
import mayday.incidents.IncidentService
import mayday.incidents.IncidentStatus
import mayday.incidents.NewIncident
import mayday.incidents.Postmortem
import mayday.incidents.PostmortemStatus
import mayday.oncall.OnCallService
import mayday.oncall.OverrideInput
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.ports.primary.Policy
import mayday.policy.domain.model.Scope
import mayday.runbooks.AlertMatch
import mayday.runbooks.RunbookInput
import mayday.runbooks.RunbookService
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.JSON
import mayday.shared.domain.model.Severity
import java.time.Instant
import org.springframework.context.annotation.Fallback

/** Schema helpers for tool definitions. */
object S {
    fun str(desc: String, enum: List<String>? = null) = buildJsonObject {
        put("type", "string"); put("description", desc)
        if (enum != null) putJsonArray("enum") { enum.forEach { add(JsonPrimitive(it)) } }
    }
    fun int(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
    fun bool(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }
    fun arr(desc: String, items: JsonObject) = buildJsonObject { put("type", "array"); put("description", desc); put("items", items) }
    fun obj(required: List<String> = emptyList(), vararg props: Pair<String, JsonObject>) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
        put("additionalProperties", false)
    }
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.strList(k: String): List<String>? = (this[k] as? JsonArray)?.map { it.jsonPrimitive.content }
private fun JsonObject.req(k: String) = str(k)?.takeIf { it.isNotBlank() } ?: throw Invalid("'$k' is required")
private fun JsonObject.instant(k: String) = str(k)?.let { runCatching { Instant.parse(it) }.getOrElse { throw Invalid("'$k' must be an ISO-8601 time") } }
private inline fun <reified E : Enum<E>> JsonObject.enum(k: String): E? = str(k)?.let { v ->
    enumValues<E>().firstOrNull { it.name.equals(v, true) } ?: throw Invalid("'$k' has an unknown value '$v'")
}

/**
 * The application's use cases exposed as tools. The MCP server exposes them to external agents and the built-in agent
 * calls them directly. Every call runs with the caller's principal, so RBAC is the same as in the web interface.
 */
@Service
@Fallback
class MaydayTools(
    private val incidents: IncidentService,
    private val alerts: AlertService,
    private val directory: Directory,
    private val policy: Policy,
    private val identity: IdentityService,
    private val agents: AgentService,
    private val onCall: OnCallService,
    private val runbooks: RunbookService,
) : ToolCatalog {
    private class Tool(val spec: ToolSpec, val handler: suspend (Principal, JsonObject, Gate) -> JsonElement)

    /** Checks the MCP write switch for external callers. */
    private inner class Gate(val internal: Boolean) {
        suspend fun write(teamIds: List<String>) {
            if (!internal && !policy.bool(Keys.MCP_WRITE, teamIds)) {
                throw Forbidden("MCP write access is turned off for these teams. An administrator can turn on '${Keys.MCP_WRITE}'.")
            }
        }
        suspend fun incident(p: Principal, ref: String) = incidents.get(p, ref).also { write(it.teamIds) }
        suspend fun alert(p: Principal, id: String) = alerts.get(p, id).also { write(listOf(it.teamId)) }
    }

    private val sevs = Severity.entries.map { it.name }
    private val list = listOf(
        Tool(ToolSpec("list_incidents", "List incidents, newest first. Filter by status, severity, team or text.",
            S.obj(emptyList(),
                "status" to S.str("Incident status", IncidentStatus.entries.map { it.name }),
                "severity" to S.str("Severity", sevs),
                "team" to S.str("Team id or slug"),
                "query" to S.str("Text to search in key and title"),
                "open_only" to S.bool("Only open incidents"),
                "limit" to S.int("Maximum number of results, 1-100"),
            ))) { p, a, _ ->
            val statuses = a.enum<IncidentStatus>("status")?.let { setOf(it) }
                ?: if (a.bool("open_only") == true) IncidentStatus.entries.filter { it.open }.toSet() else emptySet()
            val f = IncidentFilter(statuses, a.enum<Severity>("severity")?.let { setOf(it) } ?: emptySet(),
                a.str("team")?.let { setOf(directory.team(it).id) } ?: emptySet(), a.str("query"))
            JSON.encodeToJsonElement(incidents.list(p, f, null, a.int("limit") ?: 25).items.map { summary(it) })
        },
        Tool(ToolSpec("get_incident", "Get one incident with its timeline, postmortem and runbook.",
            S.obj(listOf("ref"), "ref" to S.str("Incident key (INC-42), number or id")))) { p, a, _ ->
            val inc = incidents.get(p, a.req("ref"))
            buildJsonObject {
                put("incident", JSON.encodeToJsonElement(inc))
                put("timeline", JSON.encodeToJsonElement(incidents.timeline(p, inc.id).takeLast(300)))
            }
        },
        Tool(ToolSpec("list_alerts", "List alerts, newest first.",
            S.obj(emptyList(),
                "status" to S.str("Alert status", AlertStatus.entries.map { it.name }),
                "severity" to S.str("Severity", sevs),
                "team" to S.str("Team id or slug"),
                "query" to S.str("Text to search in the title"),
                "limit" to S.int("Maximum number of results, 1-100"),
            ))) { p, a, _ ->
            val f = AlertFilter(a.enum<AlertStatus>("status")?.let { setOf(it) } ?: emptySet(),
                a.enum<Severity>("severity")?.let { setOf(it) } ?: emptySet(),
                a.str("team")?.let { setOf(directory.team(it).id) } ?: emptySet(), a.str("query"))
            JSON.encodeToJsonElement(alerts.list(p, f, null, a.int("limit") ?: 25).items)
        },
        Tool(ToolSpec("get_alert", "Get one alert with its updates.", S.obj(listOf("id"), "id" to S.str("Alert id")))) { p, a, _ ->
            JSON.encodeToJsonElement(alerts.get(p, a.req("id")))
        },
        Tool(ToolSpec("list_teams", "List teams and projects.", S.obj())) { p, _, _ ->
            Access.requireRead(p)
            buildJsonObject {
                put("teams", JSON.encodeToJsonElement(directory.teams()))
                put("projects", JSON.encodeToJsonElement(directory.projects()))
            }
        },
        Tool(ToolSpec("get_on_call", "Get who is on call now (or at a given time) for each schedule of the teams.",
            S.obj(emptyList(), "teams" to S.arr("Team ids or slugs. Empty means all teams.", S.str("Team")), "at" to S.str("ISO-8601 time. Default: now")))) { p, a, _ ->
            JSON.encodeToJsonElement(onCall.onCall(p, a.strList("teams").orEmpty(), a.instant("at")))
        },
        Tool(ToolSpec("add_schedule_override", "Put a person on call for a schedule for a period. Team members can add only themselves; team owners can add any team member.",
            S.obj(listOf("schedule_id", "user_id", "starts_at", "ends_at"), "schedule_id" to S.str("Schedule id"), "user_id" to S.str("User id of the person who covers"),
                "starts_at" to S.str("ISO-8601 start"), "ends_at" to S.str("ISO-8601 end"), "reason" to S.str("Why, for example 'Ana is sick'")), write = true)) { p, a, g ->
            val schedule = onCall.schedule(p, a.req("schedule_id"))
            g.write(listOf(schedule.teamId))
            JSON.encodeToJsonElement(onCall.createOverride(p, OverrideInput(schedule.id, a.req("user_id"),
                a.instant("starts_at") ?: throw Invalid("'starts_at' is required"), a.instant("ends_at") ?: throw Invalid("'ends_at' is required"), a.str("reason").orEmpty())))
        },
        Tool(ToolSpec("get_settings", "Get the effective settings of a team, or of the organization when no team is given.",
            S.obj(emptyList(), "team" to S.str("Team id or slug")))) { p, a, _ ->
            Access.requireRead(p)
            val r = a.str("team")?.let { policy.effectiveAt(Scope.TEAM, directory.team(it).id) } ?: policy.effectiveAt(Scope.ORG, "org")
            JSON.encodeToJsonElement(r)
        },
        Tool(ToolSpec("create_incident", "Declare a new incident.",
            S.obj(listOf("title", "severity", "teams"),
                "title" to S.str("Short title"),
                "description" to S.str("What is happening"),
                "severity" to S.str("Severity", sevs),
                "teams" to S.arr("Responder team ids or slugs", S.str("Team")),
                "impact_started_at" to S.str("ISO-8601 time when impact started"),
            ), write = true)) { p, a, g ->
            if (automatic(p, g.internal)) throw Forbidden("The built-in agent declares incidents only on behalf of a person. Add your findings to the current incident.")
            val teams = a.strList("teams")?.map { directory.team(it).id } ?: throw Invalid("'teams' is required")
            g.write(teams)
            val inc = incidents.declare(p, NewIncident(a.req("title"), a.str("description").orEmpty(),
                a.enum<Severity>("severity") ?: throw Invalid("'severity' is required"), teams, impactStartedAt = a.instant("impact_started_at")))
            summary(inc)
        },
        Tool(ToolSpec("update_incident", "Change status, severity, title, description, teams or impact times of an incident.",
            S.obj(listOf("ref"),
                "ref" to S.str("Incident key, number or id"),
                "status" to S.str("New status", IncidentStatus.entries.map { it.name }),
                "severity" to S.str("New severity", sevs),
                "title" to S.str("New title"),
                "description" to S.str("New description"),
                "teams" to S.arr("Responder team ids or slugs", S.str("Team")),
                "impact_started_at" to S.str("ISO-8601"),
                "impact_ended_at" to S.str("ISO-8601"),
                "discovered_at" to S.str("ISO-8601"),
            ), write = true)) { p, a, g ->
            val inc = g.incident(p, a.req("ref"))
            val updated = incidents.update(p, inc.id, IncidentPatch(
                title = a.str("title"), description = a.str("description"), severity = a.enum<Severity>("severity"),
                status = a.enum<IncidentStatus>("status"), teamIds = a.strList("teams"),
                impactStartedAt = a.instant("impact_started_at"), impactEndedAt = a.instant("impact_ended_at"), discoveredAt = a.instant("discovered_at"),
            ))
            summary(updated)
        },
        Tool(ToolSpec("add_timeline_entry", "Add an entry to the timeline of an incident.",
            S.obj(listOf("ref", "text"),
                "ref" to S.str("Incident key, number or id"),
                "text" to S.str("What happened, in one or two sentences"),
                "at" to S.str("ISO-8601 time of the event. Default is now."),
            ), write = true)) { p, a, g ->
            val inc = g.incident(p, a.req("ref"))
            JSON.encodeToJsonElement(incidents.addEntry(p, inc.id, a.req("text"), at = a.instant("at")))
        },
        Tool(ToolSpec("set_postmortem", "Create or replace the postmortem of an incident.",
            S.obj(listOf("ref", "summary"),
                "ref" to S.str("Incident key, number or id"),
                "summary" to S.str("Summary"),
                "impact" to S.str("Customer and business impact"),
                "rootCause" to S.str("Root cause and contributing factors"),
                "detection" to S.str("How the incident was detected"),
                "resolution" to S.str("How the incident was resolved"),
                "lessons" to S.str("What went well, what went wrong, where we got lucky"),
                "actionItems" to S.arr("Follow-up actions", S.obj(listOf("text"), "text" to S.str("Action"), "owner" to S.str("Owner"))),
                "status" to S.str("Postmortem status", PostmortemStatus.entries.map { it.name }),
            ), write = true)) { p, a, g ->
            val inc = g.incident(p, a.req("ref"))
            val items = (a["actionItems"] as? JsonArray)?.map { it.jsonObject }?.map { ActionItem(it.req("text"), it.str("owner").orEmpty()) } ?: emptyList()
            val pm = Postmortem(
                status = a.enum<PostmortemStatus>("status") ?: PostmortemStatus.DRAFT,
                summary = a.req("summary"), impact = a.str("impact").orEmpty(), rootCause = a.str("rootCause").orEmpty(),
                detection = a.str("detection").orEmpty(), resolution = a.str("resolution").orEmpty(), lessons = a.str("lessons").orEmpty(),
                actionItems = items,
            )
            summary(incidents.savePostmortem(p, inc.id, pm))
        },
        Tool(ToolSpec("save_runbook", "Save a runbook (standard operating procedure) for an incident. Use ASD-STE100.",
            S.obj(listOf("ref", "title", "body"),
                "ref" to S.str("Incident key, number or id"),
                "title" to S.str("Runbook title"),
                "body" to S.str("Runbook in Markdown"),
            ), write = true)) { p, a, g ->
            val inc = g.incident(p, a.req("ref"))
            summary(incidents.saveRunbook(p, inc.id, a.str("title").orEmpty(), a.req("body")))
        },
        Tool(ToolSpec("save_resolution", "Write how the issue was solved.",
            S.obj(listOf("ref", "notes"), "ref" to S.str("Incident key, number or id"), "notes" to S.str("Resolution notes")), write = true)) { p, a, g ->
            val inc = g.incident(p, a.req("ref"))
            summary(incidents.saveResolution(p, inc.id, a.req("notes")))
        },
        Tool(ToolSpec("send_alert", "Send an alert signal to Mayday.",
            S.obj(listOf("title", "team"),
                "title" to S.str("Alert title"), "team" to S.str("Team id or slug"), "severity" to S.str("Severity", sevs),
                "description" to S.str("Details"), "fingerprint" to S.str("Deduplication key"),
            ), write = true)) { p, a, g ->
            val team = directory.team(a.req("team"))
            g.write(listOf(team.id))
            JSON.encodeToJsonElement(alerts.ingest(p, AlertSignal(a.req("title"), a.enum<Severity>("severity") ?: Severity.SEV3, team.id,
                source = "mcp:${p.actor.name}", fingerprint = a.str("fingerprint"), description = a.str("description").orEmpty())))
        },
        Tool(ToolSpec("acknowledge_alert", "Acknowledge an alert.", S.obj(listOf("id"), "id" to S.str("Alert id")), write = true)) { p, a, g ->
            JSON.encodeToJsonElement(alerts.acknowledge(p, g.alert(p, a.req("id")).id))
        },
        Tool(ToolSpec("resolve_alert", "Resolve an alert.", S.obj(listOf("id"), "id" to S.str("Alert id"), "note" to S.str("Why it is resolved")), write = true)) { p, a, g ->
            JSON.encodeToJsonElement(alerts.resolve(p, g.alert(p, a.req("id")).id, a.str("note").orEmpty()))
        },
        Tool(ToolSpec("add_alert_update", "Add an update to an alert.", S.obj(listOf("id", "text"), "id" to S.str("Alert id"), "text" to S.str("Update")), write = true)) { p, a, g ->
            JSON.encodeToJsonElement(alerts.addUpdate(p, g.alert(p, a.req("id")).id, a.req("text")))
        },
        Tool(ToolSpec("list_runbooks", "List the runbooks of a team: drafts and runbooks that a person approved for agentic use on a type of alert.",
            S.obj(listOf("team"), "team" to S.str("Team id or slug")))) { p, a, _ ->
            JSON.encodeToJsonElement(runbooks.list(p, a.req("team")))
        },
        Tool(ToolSpec("get_runbook", "Get one runbook with its procedure, the alerts it covers, the allowed tools and its approval.",
            S.obj(listOf("id"), "id" to S.str("Runbook id")))) { p, a, _ ->
            JSON.encodeToJsonElement(runbooks.get(p, a.req("id")))
        },
        Tool(ToolSpec("draft_runbook", "Create a runbook draft, or change a runbook. A change makes it a draft again: a team owner must approve it before agents follow it.",
            S.obj(listOf("title", "body"),
                "id" to S.str("Runbook id. Empty creates a new draft."),
                "team" to S.str("Team id or slug. Required for a new draft."),
                "title" to S.str("Title"),
                "body" to S.str("Procedure in Markdown, ASD-STE100: Symptoms, Checks, Procedure, Verification, Escalation"),
                "source" to S.str("Alert source that the runbook covers, for example prometheus"),
                "labels" to buildJsonObject { put("type", "object"); put("description", "Alert labels that must all be equal"); putJsonObject("additionalProperties") { put("type", "string") } },
                "fingerprint" to S.str("Alert fingerprint pattern. * matches any text."),
                "allowed_tools" to S.arr("Write tools that an agent can call when it follows the runbook. resolve_alert lets it resolve the alert.", S.str("Tool name")),
                "version" to S.int("Version that you read, for a change"),
            ), write = true)) { p, a, g ->
            val labels = (a["labels"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
            val match = AlertMatch(a.str("source").orEmpty(), labels, a.str("fingerprint").orEmpty())
            val id = a.str("id")?.takeIf { it.isNotBlank() }
            val rb = if (id == null) {
                val team = directory.team(a.req("team"))
                g.write(listOf(team.id))
                runbooks.create(p, RunbookInput(team.id, a.req("title"), a.req("body"), match, a.strList("allowed_tools").orEmpty()))
            } else {
                g.write(listOf(runbooks.get(p, id).teamId))
                runbooks.update(p, id, RunbookInput(title = a.req("title"), body = a.req("body"), match = match, allowedTools = a.strList("allowed_tools").orEmpty()), a.int("version")?.toLong())
            }
            JSON.encodeToJsonElement(rb)
        },
        Tool(ToolSpec("approve_runbook", "Team owners: approve a runbook for agentic use. Only a person can approve. Give the version that you read.",
            S.obj(listOf("id", "version"), "id" to S.str("Runbook id"), "version" to S.int("Version that you read")), write = true)) { p, a, g ->
            g.write(listOf(runbooks.get(p, a.req("id")).teamId))
            JSON.encodeToJsonElement(runbooks.approve(p, a.req("id"), a.int("version")?.toLong() ?: throw Invalid("'version' is required")))
        },
        Tool(ToolSpec("revoke_runbook", "Team owners: stop the agentic use of a runbook. Agents that follow it then raise their alerts to a person.",
            S.obj(listOf("id"), "id" to S.str("Runbook id")), write = true)) { p, a, g ->
            g.write(listOf(runbooks.get(p, a.req("id")).teamId))
            JSON.encodeToJsonElement(runbooks.revoke(p, a.req("id")))
        },
        Tool(ToolSpec("claim_agent_runs", "For pull agents: claim queued runs for the calling agent identity.",
            S.obj(emptyList(), "limit" to S.int("Maximum runs, 1-50")))) { p, a, _ ->
            JSON.encodeToJsonElement(agents.claim(p, a.int("limit") ?: 5))
        },
        Tool(ToolSpec("report_agent_run", "For agents: report progress or the result of a run.",
            S.obj(listOf("run_id", "state"),
                "run_id" to S.str("Run id"),
                "state" to S.str("Progress or final state", listOf("progress", "succeeded", "failed")),
                "text" to S.str("Progress note, final report or error"),
            ))) { p, a, _ ->
            val id = a.req("run_id")
            val text = a.str("text").orEmpty()
            val r = when (a.req("state")) {
                "progress" -> agents.progress(p, id, text)
                "succeeded" -> agents.complete(p, id, true, text, "")
                "failed" -> agents.complete(p, id, false, "", text)
                else -> throw Invalid("Unknown state")
            }
            JSON.encodeToJsonElement(r)
        },
        Tool(ToolSpec("set_setting", "Administrators: set a setting at organization, project or team level.",
            S.obj(listOf("scope", "key", "value"),
                "scope" to S.str("Level", Scope.entries.map { it.name }),
                "scope_id" to S.str("Project or team id or slug. Not used for ORG."),
                "key" to S.str("Setting key"),
                "value" to S.str("New value"),
                "enforcement" to S.str("Enforcement for lower levels", Enforcement.entries.map { it.name }),
            ), write = true, admin = true)) { p, a, g ->
            g.write(emptyList())
            val scope = a.enum<Scope>("scope") ?: throw Invalid("'scope' is required")
            JSON.encodeToJsonElement(policy.set(p, scope, a.str("scope_id") ?: "org", a.req("key"), a.req("value"), a.enum<Enforcement>("enforcement") ?: Enforcement.NONE))
        },
        Tool(ToolSpec("list_users", "Administrators: list users and their roles.",
            S.obj(emptyList(), "query" to S.str("Name or email"), "limit" to S.int("1-200")), admin = true)) { p, a, _ ->
            Access.requireAdmin(p)
            JSON.encodeToJsonElement(identity.list(p, a.str("query"), null, a.int("limit") ?: 50).items)
        },
        Tool(ToolSpec("set_user_role", "Administrators: change the organization role of a user.",
            S.obj(listOf("user_id", "role"), "user_id" to S.str("User id"), "role" to S.str("Role", OrgRole.entries.map { it.name })),
            write = true, admin = true)) { p, a, g ->
            g.write(emptyList())
            JSON.encodeToJsonElement(identity.updateUser(p, a.req("user_id"), role = a.enum<OrgRole>("role")))
        },
    )

    private val byName = list.associateBy { it.spec.name }

    private fun summary(i: mayday.incidents.Incident) = buildJsonObject {
        put("key", i.key); put("id", i.id); put("title", i.title); put("severity", i.severity.name); put("status", i.status.name)
        put("teamIds", JSON.encodeToJsonElement(i.teamIds)); put("reportedAt", i.reportedAt.toString())
        i.resolvedAt?.let { put("resolvedAt", it.toString()) }
    }

    /**
     * The built-in agent without a person behind it runs an automatic task (analysis, remediation, postmortem).
     * It must not declare new incidents. External agents and the built-in agent on behalf of a person may.
     */
    private fun automatic(p: Principal, internal: Boolean) = internal && p.isAgent && !p.isDelegated

    override suspend fun tools(principal: Principal, internal: Boolean): List<ToolSpec> = list.map { it.spec }.filter { spec ->
        when {
            spec.admin -> Access.isAdmin(principal)
            spec.name in setOf("claim_agent_runs", "report_agent_run") -> principal.isAgent && !internal
            spec.name == "create_incident" && automatic(principal, internal) -> false
            spec.write -> principal.role.rank >= OrgRole.MEMBER.rank && principal.has(mayday.identity.TokenScope.WRITE)
            else -> true
        }
    }

    override suspend fun call(principal: Principal, name: String, args: JsonObject, internal: Boolean): ToolOutcome {
        val tool = byName[name] ?: return ToolOutcome("Unknown tool '$name'", true, "not_found")
        return try {
            val r = tool.handler(principal, args, Gate(internal))
            ToolOutcome(JSON.encodeToString(JsonElement.serializer(), r))
        } catch (e: DomainException) {
            ToolOutcome("${e.code}: ${e.message}", true, e.code)
        }
    }
}

/** Combines tool catalogs; names of later catalogs get a prefix when they collide. */
class CompositeCatalog(private val parts: List<ToolCatalog>) : ToolCatalog {
    override suspend fun tools(principal: Principal, internal: Boolean) = parts.flatMap { it.tools(principal, internal) }.distinctBy { it.name }

    override suspend fun call(principal: Principal, name: String, args: JsonObject, internal: Boolean): ToolOutcome {
        for (p in parts) if (p.tools(principal, internal).any { it.name == name }) return p.call(principal, name, args, internal)
        return ToolOutcome("Unknown tool '$name'", true, "not_found")
    }
}
