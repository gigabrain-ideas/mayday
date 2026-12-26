package mayday.shared.domain.secondary.inmemory

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.McpServerConfig
import mayday.agents.domain.model.RunStatus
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
import mayday.history.domain.model.Subject
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.model.AlertCount
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.incidents.domain.secondary.ReportSource
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.model.UnpagedAlert
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.User
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.secondary.ChangeRequestRepository
import mayday.policy.domain.secondary.SettingRepository
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.secondary.RunbookRepository
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Page
import mayday.shared.domain.secondary.AdapterStore
import mayday.shared.domain.secondary.Store
import mayday.shared.domain.secondary.inmemory.documents.DocumentCodec
import mayday.shared.domain.secondary.inmemory.documents.Documents
import mayday.shared.infrastructure.json.JSON
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Single-node store: all data lives in memory, every change is appended to a JSON-lines journal.
 * The journal is compacted at start. Without a directory the store is ephemeral (tests, demos).
 */
class Journal(
    private val file: Path?,
) {
    private var writer: BufferedWriter? = null

    fun replay(apply: (String, String, JsonElement?) -> Unit) {
        if (file == null || !Files.exists(file)) return
        Files.newBufferedReader(file).useLines { lines ->
            lines.filter { it.isNotBlank() }.forEach { line ->
                val o = runCatching { JSON.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEach
                apply(o["c"]!!.jsonPrimitive.content, o["id"]!!.jsonPrimitive.content, o["v"])
            }
        }
    }

    fun open(snapshot: Sequence<String>) {
        if (file == null) return
        Files.createDirectories(file.toAbsolutePath().parent)
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.newBufferedWriter(tmp).use { w ->
            snapshot.forEach {
                w.write(it)
                w.newLine()
            }
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        writer = Files.newBufferedWriter(file, StandardOpenOption.APPEND)
    }

    @Synchronized
    fun write(
        collection: String,
        id: String,
        value: JsonElement?,
    ) {
        val w = writer ?: return
        w.write(line(collection, id, value))
        w.newLine()
        w.flush()
    }

    fun close() {
        writer?.close()
    }

    companion object {
        fun line(
            collection: String,
            id: String,
            value: JsonElement?,
        ) = JSON.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("c", collection)
                put("id", id)
                if (value != null) put("v", value)
            },
        )
    }
}

class Coll<K : Any, T>(
    val name: String,
    private val ser: DocumentCodec<T, *>,
    private val journal: Journal,
    private val key: (String) -> K,
) {
    val map = ConcurrentHashMap<K, T>()

    fun put(
        id: K,
        v: T,
    ) {
        map.compute(id) { _, _ -> v.also { journal.write(name, id.toString(), ser.encodeToElement(it)) } }
    }

    /** Reads, changes and journals the value as one step. */
    fun update(
        id: K,
        change: (T) -> T,
    ) {
        map.computeIfPresent(id) { _, v -> change(v).also { journal.write(name, id.toString(), ser.encodeToElement(it)) } }
    }

    fun remove(id: K) {
        if (map.remove(id) != null) journal.write(name, id.toString(), null)
    }

    fun load(
        id: String,
        v: JsonElement?,
    ) {
        val k = key(id)
        if (v == null) map.remove(k) else map[k] = ser.decode(v)
    }

    fun dump(): Sequence<String> = map.entries.asSequence().map { (id, v) -> Journal.line(name, id.toString(), ser.encodeToElement(v)) }

    companion object {
        operator fun <T> invoke(
            name: String,
            ser: DocumentCodec<T, *>,
            journal: Journal,
        ) = Coll(name, ser, journal, UUID::fromString)
    }
}

class MemoryStore(
    dataDir: Path?,
) : AdapterStore,
    AutoCloseable {
    private val journal = Journal(dataDir?.resolve("mayday.journal"))

    private val projectsC = Coll("projects", Documents.project, journal)
    private val teamsC = Coll("teams", Documents.team, journal)
    private val usersC = Coll("users", Documents.user, journal)
    private val settingsC = Coll("settings", Documents.settingValue, journal) { it }
    private val requestsC = Coll("change_requests", Documents.changeRequest, journal)
    private val incidentsC = Coll("incidents", Documents.incident, journal)

    /** The journal name stays "timeline": earlier journals hold incident entries under it. */
    private val activityC = Coll("timeline", Documents.activityEntry, journal)
    private val alertsC = Coll("alerts", Documents.alert, journal)
    private val agentsC = Coll("agents", Documents.agentConfig, journal)
    private val runsC = Coll("runs", Documents.agentRun, journal)
    private val mcpC = Coll("mcp_servers", Documents.mcpServerConfig, journal)
    private val configC = Coll("config", Documents.llmConfig, journal) { it }
    private val schedulesC = Coll("schedules", Documents.schedule, journal)
    private val overridesC = Coll("schedule_overrides", Documents.scheduleOverride, journal)
    private val groupsC = Coll("directory_groups", Documents.directoryGroup, journal)
    private val escalationPoliciesC = Coll("escalation_policies", Documents.escalationPolicy, journal)
    private val escalationsC = Coll("escalations", Documents.escalation, journal)
    private val runbooksC = Coll("runbooks", Documents.runbook, journal)
    private val definitionsC = Coll("alert_definitions", Documents.alertDefinition, journal)
    private val all =
        listOf(
            projectsC,
            teamsC,
            usersC,
            settingsC,
            requestsC,
            incidentsC,
            activityC,
            alertsC,
            agentsC,
            runsC,
            mcpC,
            configC,
            schedulesC,
            overridesC,
            groupsC,
            escalationPoliciesC,
            escalationsC,
            runbooksC,
            definitionsC,
        )

    private val incidentOrder = ConcurrentSkipListMap<Long, UUID>(reverseOrder())
    private val counter = AtomicLong(0)
    private val activityBySubject = ConcurrentHashMap<String, CopyOnWriteArrayList<ActivityEntry>>()
    private val alertOrder = ConcurrentSkipListMap<AlertPosition, UUID>(reverseOrder())
    private val alertByFingerprint = ConcurrentHashMap<String, UUID>()
    private val usersByEmail = ConcurrentHashMap<String, UUID>()
    private val usersByExternal = ConcurrentHashMap<String, UUID>()
    private val alertsByIncident = ConcurrentHashMap<UUID, ConcurrentSkipListMap<AlertPosition, UUID>>()

    init {
        val byName = all.associateBy { it.name }
        journal.replay { c, id, v -> if (c == "counter") counter.set(v!!.jsonPrimitive.content.toLong()) else byName[c]?.load(id, v) }
        incidentsC.map.values.forEach {
            incidentOrder[it.number] = it.id
            if (it.number > counter.get()) counter.set(it.number)
        }
        activityC.map.values.sortedBy { it.at }.forEach {
            activityBySubject.computeIfAbsent(
                it.subject.key,
            ) { CopyOnWriteArrayList() } += it
        }
        alertsC.map.values
            .sortedBy { it.firstSeenAt }
            .forEach { indexAlert(it) }
        usersC.map.values.forEach { indexUser(it) }
        journal.open(
            all.asSequence().flatMap { it.dump() } +
                sequenceOf(Journal.line("counter", "incident", JsonPrimitive(counter.get().toString()))),
        )
    }

    override fun close() {
        journal.close()
    }

    /** Empties the memory, like TRUNCATE on PostgreSQL. The journal keeps its lines. */
    internal fun clear() {
        all.forEach { it.map.clear() }
        listOf(incidentOrder, activityBySubject, alertOrder, alertByFingerprint, usersByEmail, usersByExternal, alertsByIncident).forEach {
            it.clear()
        }
        counter.set(0)
    }

    private fun indexAlert(
        a: Alert,
        old: Alert? = null,
    ) {
        alertOrder[AlertPosition(a)] = a.id
        a.incidentId?.let { alertsByIncident.computeIfAbsent(it) { ConcurrentSkipListMap() }[AlertPosition(a)] = a.id }
        if (old?.incidentId != null &&
            (old.incidentId != a.incidentId || AlertPosition(old) != AlertPosition(a))
        ) {
            alertsByIncident[old.incidentId]?.remove(AlertPosition(old))
        }
        alertByFingerprint.merge("${a.teamIds.sorted()}|${a.fingerprint}", a.id) { cur, new ->
            if ((
                    alertsC.map[cur]?.firstSeenAt
                        ?: Instant.MIN
                ) >
                a.firstSeenAt
            ) {
                cur
            } else {
                new
            }
        }
    }

    private fun indexUser(u: User) {
        usersByEmail[u.email] = u.id
        u.externalId?.let { usersByExternal[it] = u.id }
    }

    private fun <T> page(
        items: Sequence<T>,
        limit: Int,
        cursorOf: (T) -> String,
    ): Page<T> {
        val list = items.take(limit + 1).toList()
        return if (list.size > limit) Page(list.take(limit), cursorOf(list[limit - 1])) else Page(list)
    }

    /** The alerts of an incident are the alerts that point to it, oldest first. */
    private fun withAlerts(i: Incident) = i.copy(alertIds = alertsByIncident[i.id]?.values?.let(::ArrayList).orEmpty())

    /** The creation order that the ports promise. */
    private fun <T> Collection<T>.oldestFirst(
        createdAt: (T) -> Instant,
        id: (T) -> UUID,
    ) = sortedWith(compareBy(createdAt, id))

    /** History is never deleted: a row that history refers to stays. */
    private fun keep(inUse: Boolean) {
        if (inUse) throw Conflict("It is in use. The audit trail keeps its references.")
    }

    private fun historyActors(): Sequence<Actor> =
        alertsC.map.values
            .asSequence()
            .flatMap { a -> listOfNotNull(a.acknowledgedBy, a.resolvedBy) } +
            activityC.map.values
                .asSequence()
                .map { it.actor } +
            incidentsC.map.values
                .asSequence()
                .flatMap { listOfNotNull(it.createdBy, it.postmortem?.updatedBy) } +
            runsC.map.values
                .asSequence()
                .flatMap { listOfNotNull(it.requestedBy, it.approvedBy) } +
            runbooksC.map.values
                .asSequence()
                .flatMap { listOfNotNull(it.createdBy, it.approvedBy, it.revokedBy) } +
            requestsC.map.values
                .asSequence()
                .flatMap { listOfNotNull(it.requestedBy, it.decidedBy) } +
            settingsC.map.values
                .asSequence()
                .map { it.updatedBy }

    private fun inRange(
        t: Instant,
        from: Instant?,
        to: Instant?,
    ) = (from == null || !t.isBefore(from)) && (to == null || t.isBefore(to))

    override val projects =
        object : ProjectRepository {
            override suspend fun get(id: UUID) = projectsC.map[id]

            override suspend fun list() = projectsC.map.values.oldestFirst({ it.createdAt }, { it.id })

            override suspend fun save(project: Project) = projectsC.put(project.id, project)

            override suspend fun delete(id: UUID) {
                keep(
                    teamsC.map.values.any { it.projectId == id } ||
                        requestsC.map.values.any { it.scope == Scope.PROJECT && it.scopeId == id },
                )
                projectsC.remove(id)
                settingsC.map.values
                    .filter { it.scope == Scope.PROJECT && it.scopeId == id }
                    .forEach { settingsC.remove(it.id) }
                synchronized(users) {
                    usersC.map.values
                        .filter { id in it.projectAdmin }
                        .forEach { usersC.put(it.id, it.copy(projectAdmin = it.projectAdmin - id)) }
                }
            }
        }

    override val teams =
        object : TeamRepository {
            override suspend fun get(id: UUID) = teamsC.map[id]

            override suspend fun byAlertLabel(label: String) = teamsC.map.values.firstOrNull { it.alertLabel == label }

            override suspend fun list() = teamsC.map.values.oldestFirst({ it.createdAt }, { it.id })

            override suspend fun save(team: Team) = teamsC.put(team.id, team)

            override suspend fun delete(id: UUID) {
                keep(
                    alertsC.map.values.any { id in it.teamIds } || incidentsC.map.values.any { id in it.teamIds } ||
                        runbooksC.map.values.any { id in it.teamIds || id == it.proposedByTeam || id == it.amendedByTeam } ||
                        agentsC.map.values.any { a -> a.triggers.any { id in it.teamIds } } ||
                        definitionsC.map.values.any { id in it.teamIds } ||
                        schedulesC.map.values.any { id in it.teamIds } || escalationPoliciesC.map.values.any { it.teamId == id } ||
                        requestsC.map.values.any { it.scope == Scope.TEAM && it.scopeId == id },
                )
                teamsC.remove(id)
                settingsC.map.values
                    .filter { it.scope == Scope.TEAM && it.scopeId == id }
                    .forEach { settingsC.remove(it.id) }
                synchronized(users) {
                    usersC.map.values
                        .filter { id in it.teams }
                        .forEach { usersC.put(it.id, it.copy(teams = it.teams - id)) }
                }
                agentsC.map.values
                    .filter { id in it.teams }
                    .forEach { a -> agentsC.update(a.id) { it.copy(teams = it.teams - id) } }
            }
        }

    override val users: UserRepository = Users()

    /** Open, so the Spring cache can proxy it. */
    open inner class Users : UserRepository {
        override suspend fun get(id: UUID) = usersC.map[id]

        override suspend fun byEmail(email: String) = usersByEmail[email.lowercase()]?.let { usersC.map[it] }

        override suspend fun byExternalId(externalId: String) = usersByExternal[externalId]?.let { usersC.map[it] }

        override suspend fun count() = usersC.map.size.toLong()

        override suspend fun withAgentAdmin() = usersC.map.values.filter { it.allowAgentAdmin }

        override suspend fun byTeam(teamId: UUID) = usersC.map.values.filter { teamId in it.teams }

        override suspend fun byIds(ids: Collection<UUID>) = ids.mapNotNull { usersC.map[it] }

        override suspend fun withGroups(keys: Set<String>) =
            usersC.map.values.filter { u ->
                u.idpGroups.any { it in keys } ||
                    u.scimGroups.any { it in keys }
            }

        override suspend fun byScimExternalId(externalId: String) = usersC.map.values.firstOrNull { it.scimExternalId == externalId }

        override suspend fun list(
            query: String?,
            cursor: String?,
            limit: Int,
        ): Page<User> {
            val q = query?.lowercase()?.trim().orEmpty()
            val seq =
                usersC.map.values
                    .asSequence()
                    .sortedBy { it.email }
                    .filter { cursor == null || it.email > cursor }
                    .filter { q.isEmpty() || it.email.contains(q) || it.name.lowercase().contains(q) }
            return page(seq, limit) { it.email }
        }

        override suspend fun save(user: User) =
            synchronized(this) {
                val sameKey =
                    listOfNotNull(
                        usersByEmail[user.email],
                        user.externalId?.let { usersByExternal[it] },
                        user.scimExternalId?.takeIf { it != usersC.map[user.id]?.scimExternalId }?.let { ext ->
                            usersC.map.values
                                .firstOrNull { it.scimExternalId == ext && it.id != user.id }
                                ?.id
                        },
                    )
                if (sameKey.any { it != user.id }) throw Conflict("A user with this email or external ID exists")
                usersC.map[user.id]?.let { old ->
                    if (old.email != user.email) usersByEmail.remove(old.email)
                    if (old.externalId != null && old.externalId != user.externalId) usersByExternal.remove(old.externalId)
                }
                usersC.put(user.id, user)
                indexUser(user)
            }
    }

    override val settings =
        object : SettingRepository {
            override suspend fun all() = settingsC.map.values.let(::ArrayList)

            override suspend fun save(value: SettingValue) = settingsC.put(value.id, value)

            override suspend fun delete(value: SettingValue) = settingsC.remove(value.id)
        }

    override val changeRequests =
        object : ChangeRequestRepository {
            override suspend fun get(id: UUID) = requestsC.map[id]

            override suspend fun list(status: ChangeRequestStatus?) =
                requestsC.map.values
                    .filter { status == null || it.status == status }
                    .oldestFirst({ it.createdAt }, { it.id })

            override suspend fun save(request: ChangeRequest) = requestsC.put(request.id, request)
        }

    private val incidentRows = Incidents()
    override val incidents: IncidentRepository = incidentRows

    /** Open, so the Spring cache can proxy it. */
    open inner class Incidents : IncidentRepository {
        override suspend fun nextNumber(): Long {
            val n = counter.incrementAndGet()
            journal.write("counter", "incident", JsonPrimitive(n.toString()))
            return n
        }

        override suspend fun get(id: UUID) = incidentsC.map[id]?.let(::withAlerts)

        override suspend fun byNumber(number: Long) = incidentOrder[number]?.let { incidentsC.map[it] }?.let(::withAlerts)

        override suspend fun save(
            incident: Incident,
            expectedVersion: Long?,
        ) = synchronized(this) {
            val cur = incidentsC.map[incident.id]
            if (expectedVersion == null && cur != null) throw Conflict("Incident exists")
            if (expectedVersion != null && cur?.version != expectedVersion) throw Conflict("The incident changed. Reload and try again.")
            put(incident)
        }

        override suspend fun saveOpenedBy(
            alertId: UUID,
            incident: Incident,
        ) = synchronized(alertRows) {
            val alert = alertsC.map[alertId]?.takeIf { it.incidentId == null } ?: throw Conflict("The alert already has an incident")
            put(incident)
            val linked = alert.copy(incidentId = incident.id, version = alert.version + 1)
            alertsC.put(alertId, linked)
            indexAlert(linked, alert)
        }

        private fun put(incident: Incident) {
            incidentsC.put(incident.id, incident)
            incidentOrder[incident.number] = incident.id
        }

        override suspend fun list(
            filter: IncidentFilter,
            cursor: String?,
            limit: Int,
        ): Page<Incident> {
            val start = cursor?.toLongOrNull()
            val src = if (start != null) incidentOrder.tailMap(start, false) else incidentOrder
            val seq =
                src.values
                    .asSequence()
                    .mapNotNull { incidentsC.map[it] }
                    .filter { matches(it, filter) }
                    .map(::withAlerts)
            return page(seq, limit) { it.number.toString() }
        }

        suspend fun scan(
            filter: IncidentFilter,
            consumer: (Incident) -> Unit,
        ) = incidentOrder.values
            .asSequence()
            .mapNotNull { incidentsC.map[it] }
            .filter {
                matches(
                    it,
                    filter,
                )
            }.map(::withAlerts)
            .forEach(consumer)

        private fun matches(
            i: Incident,
            f: IncidentFilter,
        ): Boolean {
            if (f.statuses.isNotEmpty() && i.status !in f.statuses) return false
            if (f.severities.isNotEmpty() && i.severity !in f.severities) return false
            if (f.teamIds.isNotEmpty() && i.teamIds.none { it in f.teamIds }) return false
            if (!inRange(i.reportedAt, f.from, f.to)) return false
            val q = f.query?.trim()?.lowercase()
            if (!q.isNullOrEmpty() && !"${i.key} ${i.title}".lowercase().contains(q)) return false
            return true
        }
    }

    override val activity =
        object : ActivityRepository {
            override suspend fun append(entry: ActivityEntry) {
                activityC.put(entry.id, entry)
                val list = activityBySubject.computeIfAbsent(entry.subject.key) { CopyOnWriteArrayList() }
                synchronized(list) {
                    val idx = list.indexOfLast { !it.at.isAfter(entry.at) } + 1
                    list.add(idx, entry)
                }
            }

            override suspend fun list(subject: Subject): List<ActivityEntry> = activityBySubject[subject.key]?.toList() ?: emptyList()
        }

    private val alertRows = Alerts()
    override val alerts: AlertRepository = alertRows

    /** Open, so the Spring cache can proxy it. */
    open inner class Alerts : AlertRepository {
        override suspend fun get(id: UUID) = alertsC.map[id]

        override suspend fun latestByFingerprint(
            teamIds: List<UUID>,
            fingerprint: String,
        ) = alertByFingerprint["${teamIds.sorted()}|$fingerprint"]?.let {
            alertsC.map[it]
        }

        override suspend fun save(
            alert: Alert,
            expectedVersion: Long?,
        ) = synchronized(this) {
            val cur = alertsC.map[alert.id]
            if (expectedVersion == null && cur != null) throw Conflict("Alert exists")
            if (expectedVersion != null && cur?.version != expectedVersion) throw Conflict("The alert changed. Reload and try again.")
            if (alert.status != AlertStatus.RESOLVED) {
                val latest = alertByFingerprint["${alert.teamIds.sorted()}|${alert.fingerprint}"]?.let { alertsC.map[it] }
                if (latest != null && latest.id != alert.id &&
                    latest.status != AlertStatus.RESOLVED
                ) {
                    throw Conflict("Another alert with this fingerprint is open")
                }
            }
            alertsC.put(alert.id, alert)
            indexAlert(alert, cur)
        }

        override suspend fun list(
            filter: AlertFilter,
            cursor: String?,
            limit: Int,
        ): Page<Alert> {
            val src = if (cursor != null) alertOrder.tailMap(AlertPosition.of(cursor), false) else alertOrder
            val seq =
                src.values
                    .asSequence()
                    .mapNotNull { alertsC.map[it] }
                    .filter { matches(it, filter) }
            return page(seq, limit) { AlertPosition(it).toString() }
        }

        override suspend fun count(filter: AlertFilter) =
            alertsC.map.values
                .count { matches(it, filter) }
                .toLong()

        suspend fun counts(filter: AlertFilter) =
            alertsC.map.values
                .filter { matches(it, filter) }
                .flatMap { a -> a.teamIds.filter { filter.teamIds.isEmpty() || it in filter.teamIds }.map { t -> t to a } }
                .groupBy({
                    it.first to
                        it.second.firstSeenAt
                            .atOffset(java.time.ZoneOffset.UTC)
                            .toLocalDate()
                }, { it.second })
                .map { (k, v) -> AlertCount(k.first, k.second, v.size, v.count { it.incidentId != null }) }

        private fun matches(
            a: Alert,
            f: AlertFilter,
        ): Boolean {
            if (f.statuses.isNotEmpty() && a.status !in f.statuses) return false
            if (f.severities.isNotEmpty() && a.severity !in f.severities) return false
            if (f.teamIds.isNotEmpty() && a.teamIds.none { it in f.teamIds }) return false
            if (!inRange(a.firstSeenAt, f.from, f.to)) return false
            val q = f.query?.trim()?.lowercase()
            if (!q.isNullOrEmpty() && !a.title.lowercase().contains(q)) return false
            return true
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

    override val agents: AgentRepository = Agents()

    /** Open, so the Spring cache can proxy it. */
    open inner class Agents : AgentRepository {
        override suspend fun get(id: UUID) = agentsC.map[id]

        override suspend fun list() = agentsC.map.values.oldestFirst({ it.createdAt }, { it.id })

        override suspend fun byClientId(clientId: String) = agentsC.map.values.firstOrNull { it.clientId == clientId }

        override suspend fun save(agent: Agent) = agentsC.put(agent.id, agent)

        override suspend fun delete(id: UUID) {
            keep(runsC.map.values.any { it.agentId == id } || historyActors().any { it.kind == ActorKind.AGENT && it.id == id })
            agentsC.remove(id)
        }
    }

    override val runs =
        object : RunRepository {
            override suspend fun get(id: UUID) = runsC.map[id]

            override suspend fun save(
                run: AgentRun,
                expectedVersion: Long?,
            ) = synchronized(this) {
                val cur = runsC.map[run.id]
                if (expectedVersion == null && cur != null) throw Conflict("Run exists")
                if (expectedVersion != null && cur?.version != expectedVersion) throw Conflict("The run changed")
                runsC.put(run.id, run)
            }

            override suspend fun bySubject(subjectId: UUID) = runsC.map.values.filter { it.subjectId == subjectId }

            override suspend fun recent(limit: Int) =
                runsC.map.values
                    .sortedByDescending { it.createdAt }
                    .take(limit)

            override suspend fun active() = runsC.map.values.filter { it.status.active }

            override suspend fun byDelegation(delegationId: String) = runsC.map.values.firstOrNull { it.delegationId == delegationId }

            override suspend fun claim(
                agentId: UUID,
                limit: Int,
                at: Instant,
            ): List<AgentRun> =
                synchronized(this) {
                    runsC.map.values
                        .filter { it.agentId == agentId && it.status == RunStatus.QUEUED }
                        .sortedBy { it.createdAt }
                        .take(limit)
                        .map { r ->
                            r.copy(status = RunStatus.DISPATCHED, startedAt = at, version = r.version + 1).also { runsC.put(it.id, it) }
                        }
                }
        }

    override val mcpServers =
        object : McpServerRepository {
            override suspend fun get(id: UUID) = mcpC.map[id]

            override suspend fun list() = mcpC.map.values.oldestFirst({ it.createdAt }, { it.id })

            override suspend fun save(server: McpServerConfig) = mcpC.put(server.id, server)

            override suspend fun delete(id: UUID) = mcpC.remove(id)
        }

    override val schedules =
        object : ScheduleRepository {
            override suspend fun get(id: UUID) = schedulesC.map[id]

            override suspend fun byTeam(teamId: UUID) =
                schedulesC.map.values
                    .filter { teamId in it.teamIds }
                    .oldestFirst({ it.createdAt }, { it.id })

            override suspend fun list() = schedulesC.map.values.oldestFirst({ it.createdAt }, { it.id })

            override suspend fun delete(id: UUID) {
                keep(
                    escalationPoliciesC.map.values.any { p ->
                        p.levels.any { l -> l.targets.any { it.kind == TargetKind.SCHEDULE && it.id == id } }
                    },
                )
                schedulesC.remove(id)
                overridesC.map.values
                    .filter { it.scheduleId == id }
                    .forEach { overridesC.remove(it.id) }
            }

            override suspend fun save(
                schedule: Schedule,
                expectedVersion: Long?,
            ) = synchronized(this) {
                val cur = schedulesC.map[schedule.id]
                if (expectedVersion == null && cur != null) throw Conflict("Schedule exists")
                if (expectedVersion != null &&
                    cur?.version != expectedVersion
                ) {
                    throw Conflict("The schedule changed. Reload and try again.")
                }
                schedulesC.put(schedule.id, schedule)
            }
        }

    override val overrides =
        object : OverrideRepository {
            override suspend fun get(id: UUID) = overridesC.map[id]

            override suspend fun save(override: ScheduleOverride) = overridesC.put(override.id, override)

            override suspend fun delete(id: UUID) = overridesC.remove(id)

            override suspend fun overlapping(
                scheduleId: UUID,
                from: Instant,
                to: Instant,
            ) = overridesC.map.values
                .filter { it.scheduleId == scheduleId && it.startsAt < to && it.endsAt > from }
                .oldestFirst({ it.createdAt }, { it.id })

            override suspend fun endingAfter(
                teamId: UUID,
                userId: UUID,
                after: Instant,
            ) = overridesC.map.values
                .filter { it.userId == userId && it.endsAt > after && teamId in schedulesC.map[it.scheduleId]?.teamIds.orEmpty() }
                .oldestFirst({ it.createdAt }, { it.id })
        }

    override val escalationPolicies =
        object : EscalationPolicyRepository {
            override suspend fun get(id: UUID) = escalationPoliciesC.map[id]

            override suspend fun byTeam(teamId: UUID) =
                escalationPoliciesC.map.values
                    .filter { it.teamId == teamId }
                    .oldestFirst({ it.createdAt }, { it.id })

            override suspend fun delete(id: UUID) {
                keep(escalationsC.map.values.any { it.policyId == id })
                escalationPoliciesC.remove(id)
            }

            override suspend fun save(
                policy: EscalationPolicy,
                expectedVersion: Long?,
            ) = synchronized(this) {
                val cur = escalationPoliciesC.map[policy.id]
                if (expectedVersion == null && cur != null) throw Conflict("Escalation policy exists")
                if (expectedVersion != null &&
                    cur?.version != expectedVersion
                ) {
                    throw Conflict("The escalation policy changed. Reload and try again.")
                }
                escalationPoliciesC.put(policy.id, policy)
            }
        }

    override val runbooks =
        object : RunbookRepository {
            override suspend fun get(id: UUID) = runbooksC.map[id]

            override suspend fun byTeam(teamId: UUID) =
                runbooksC.map.values
                    .filter { teamId in it.teamIds }
                    .oldestFirst({ it.createdAt }, { it.id })

            override suspend fun delete(id: UUID) {
                keep(runsC.map.values.any { it.runbookId == id } || alertsC.map.values.any { it.resolvedUnderRunbook == id })
                runbooksC.remove(id)
            }

            override suspend fun save(
                runbook: Runbook,
                expectedVersion: Long?,
            ) = synchronized(this) {
                val cur = runbooksC.map[runbook.id]
                if (expectedVersion == null && cur != null) throw Conflict("Runbook exists")
                if (expectedVersion != null && cur?.version != expectedVersion) throw Conflict("The runbook changed. Reload and try again.")
                runbooksC.put(runbook.id, runbook)
            }
        }

    override val alertDefinitions =
        object : AlertDefinitionRepository {
            override suspend fun get(id: UUID) = definitionsC.map[id]

            override suspend fun list() = definitionsC.map.values.oldestFirst({ it.createdAt }, { it.id })

            override suspend fun delete(id: UUID) {
                definitionsC.remove(id)
            }

            override suspend fun save(
                definition: AlertDefinition,
                expectedVersion: Long?,
            ) = synchronized(this) {
                val cur = definitionsC.map[definition.id]
                if (expectedVersion == null && cur != null) throw Conflict("Alert definition exists")
                if (expectedVersion != null &&
                    cur?.version != expectedVersion
                ) {
                    throw Conflict("The alert definition changed. Reload and try again.")
                }
                definitionsC.put(definition.id, definition)
            }
        }

    override val escalations =
        object : EscalationRepository {
            override suspend fun get(id: UUID) = escalationsC.map[id]

            override suspend fun save(
                escalation: Escalation,
                expectedVersion: Long?,
            ) = synchronized(this) {
                val cur = escalationsC.map[escalation.id]
                if (expectedVersion == null && cur != null) throw Conflict("Escalation exists")
                if (expectedVersion != null && cur?.version != expectedVersion) throw Conflict("The escalation changed")
                escalationsC.put(escalation.id, escalation)
            }

            override suspend fun claimDue(
                at: Instant,
                limit: Int,
                lease: java.time.Duration,
            ) = synchronized(this) {
                escalationsC.map.values
                    .asSequence()
                    .filter { it.status == EscalationStatus.ACTIVE && it.nextAt != null && it.nextAt <= at }
                    .sortedWith(compareBy({ it.nextAt }, { it.id }))
                    .take(limit)
                    .toList()
                    .map { it.copy(nextAt = at.plus(lease), version = it.version + 1).also { c -> escalationsC.put(c.id, c) } }
            }

            override suspend fun unpaged(
                from: Instant,
                to: Instant,
            ) = alertsC.map.values
                .mapNotNull { a -> a.firingSince?.let { UnpagedAlert(a.id, a.severity, a.teamIds, it) } }
                .filter { it.firingSince in from..to && escalationsC.map[it.id]?.startedAt?.isBefore(it.firingSince) != false }
                .oldestFirst({ it.firingSince }, { it.id })
        }

    override val groups =
        object : GroupRepository {
            override suspend fun get(id: UUID) = groupsC.map[id]

            override suspend fun list() = groupsC.map.values.let(::ArrayList)

            override suspend fun save(group: DirectoryGroup) = groupsC.put(group.id, group)

            override suspend fun delete(id: UUID) = groupsC.remove(id)
        }

    override val config =
        object : LlmConfigRepository {
            override suspend fun llm() = configC.map["llm"]

            override suspend fun saveLlm(config: LlmConfig) = configC.put("llm", config)
        }
}
