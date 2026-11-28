package mayday.adapters.postgres

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import mayday.agents.AgentConfig
import mayday.agents.AgentRepository
import mayday.agents.AgentRun
import mayday.agents.ConfigRepository
import mayday.agents.LlmConfig
import mayday.agents.McpServerConfig
import mayday.agents.McpServerRepository
import mayday.agents.RunRepository
import mayday.agents.RunStatus
import mayday.alerting.Alert
import mayday.alerting.AlertFilter
import mayday.alerting.AlertRepository
import mayday.directory.Project
import mayday.directory.ProjectRepository
import mayday.directory.Team
import mayday.directory.TeamRepository
import mayday.identity.ApiToken
import mayday.identity.OwnerKind
import mayday.identity.TokenRepository
import mayday.identity.User
import mayday.identity.UserRepository
import mayday.incidents.Incident
import mayday.incidents.IncidentFilter
import mayday.incidents.IncidentRepository
import mayday.incidents.TimelineEntry
import mayday.incidents.TimelineRepository
import mayday.policy.ChangeRequest
import mayday.policy.ChangeRequestRepository
import mayday.policy.ChangeRequestStatus
import mayday.policy.SettingRepository
import mayday.policy.SettingValue
import mayday.oncall.OverrideRepository
import mayday.oncall.Schedule
import mayday.oncall.ScheduleOverride
import mayday.oncall.ScheduleRepository
import mayday.escalation.Escalation
import mayday.escalation.EscalationPolicy
import mayday.escalation.EscalationPolicyRepository
import mayday.escalation.EscalationRepository
import mayday.provisioning.DirectoryGroup
import mayday.provisioning.GroupRepository
import mayday.runbooks.Runbook
import mayday.runbooks.RunbookRepository
import mayday.shared.Conflict
import mayday.shared.JSON
import mayday.shared.Page
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant

/**
 * JDBC access on the IO dispatcher. HikariCP pools the connections and resets them on return.
 * A borrow is short: the callback runs the statements and copies the raw values; callers decode after the release.
 * At most [size] callers run JDBC at a time; the others wait as suspended coroutines, not as blocked IO threads.
 * Each connection has server-side limits ([STATEMENT_TIMEOUT], [IDLE_IN_TRANSACTION_TIMEOUT], [LOCK_TIMEOUT]), and a caller
 * that finds no free connection in [CONNECTION_TIMEOUT_MS] fails with `Unavailable`, so overload fails fast instead of queueing.
 */
class Pool(
    val dataSource: HikariDataSource,
    size: Int = dataSource.maximumPoolSize,
    private val holdTimer: (Long) -> Unit = {},
    private val acquireTimeoutMs: Long = CONNECTION_TIMEOUT_MS,
) : AutoCloseable {
    /** A fifth of the connections is kept for critical work (alert intake, paging); other callers cannot take them. */
    private val reserved = size / 5
    private val general = kotlinx.coroutines.sync.Semaphore(size - reserved)
    private val critical = if (reserved > 0) kotlinx.coroutines.sync.Semaphore(reserved) else null

    suspend fun <T> withConnection(f: (Connection) -> T): T {
        val permit = acquire()
        try {
            return withContext(Dispatchers.IO) {
                val c = try { dataSource.connection } catch (e: java.sql.SQLTransientConnectionException) { throw busy() }
                val start = System.nanoTime()
                try {
                    c.use(f)
                } catch (e: java.sql.SQLException) {
                    throw if (transient(e)) busy() else e
                } finally {
                    holdTimer(System.nanoTime() - start)
                }
            }
        } finally {
            permit.release()
        }
    }

    private suspend fun acquire(): kotlinx.coroutines.sync.Semaphore {
        val reserve = critical?.takeIf { kotlin.coroutines.coroutineContext[mayday.shared.CriticalWork.Key] != null }
        // Critical work uses its reserve first and leaves the general connections to readers.
        if (reserve?.tryAcquire() == true) return reserve
        if (general.tryAcquire()) return general
        val waitOn = reserve ?: general
        kotlinx.coroutines.withTimeoutOrNull(acquireTimeoutMs) { waitOn.acquire() } ?: throw busy()
        return waitOn
    }

    private fun busy() = mayday.shared.Unavailable("The database is busy. Try again.")

    /** Lost connection (08), cancelled or timed out statement (57014), server shutdown (57P0x), lock timeout (55P03), no resources (53). */
    private fun transient(e: java.sql.SQLException): Boolean {
        val state = e.sqlState ?: return e is java.sql.SQLTransientException
        return e is java.sql.SQLTransientException || state.startsWith("08") || state == "57014" || state.startsWith("57P") || state == "55P03" || state.startsWith("53")
    }

    /** A connection outside the pool, for long-lived use such as LISTEN. */
    fun open(): Connection = DriverManager.getConnection(dataSource.jdbcUrl, java.util.Properties().apply {
        dataSource.username?.let { put("user", it) }
        dataSource.password?.let { put("password", it) }
        put("socketTimeout", "30")
        put("tcpKeepAlive", "true")
        put("ApplicationName", LISTEN_APPLICATION)
    })

    override fun close() = dataSource.close()

    companion object {
        const val STATEMENT_TIMEOUT = "3s"
        const val IDLE_IN_TRANSACTION_TIMEOUT = "5s"
        const val LOCK_TIMEOUT = "2s"
        const val CONNECTION_TIMEOUT_MS = 2_000L
        const val LISTEN_APPLICATION = "mayday-listen"

        /** [statementTimeout] and [acquireTimeoutMs] are longer for the report pool, whose queries scan many rows. */
        fun of(url: String, user: String?, password: String?, size: Int, metrics: com.zaxxer.hikari.metrics.MetricsTrackerFactory? = null,
               name: String = "mayday", statementTimeout: String = STATEMENT_TIMEOUT, acquireTimeoutMs: Long = CONNECTION_TIMEOUT_MS,
               holdTimer: (Long) -> Unit = {}) = Pool(HikariDataSource(HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            maximumPoolSize = size
            poolName = name
            connectionTimeout = acquireTimeoutMs
            leakDetectionThreshold = 5_000
            connectionInitSql = "set statement_timeout = '$statementTimeout'; set idle_in_transaction_session_timeout = '$IDLE_IN_TRANSACTION_TIMEOUT'; " +
                "set lock_timeout = '$LOCK_TIMEOUT'"
            metrics?.let { metricsTrackerFactory = it }
        }), size, holdTimer, acquireTimeoutMs)
    }
}

/**
 * [reports] is a small separate pool for report queries. A report scans many rows; with its own pool, many open report pages cannot
 * take the connections that list and detail pages need.
 */
class PostgresStore(val pool: Pool, val reports: Pool = pool) {
    init { migrate() }

    companion object {
        /** Reports scan many rows; they get more time than the default statement timeout. */
        const val REPORT_STATEMENT_TIMEOUT = "15s"
    }

    private fun migrate() = pool.dataSource.connection.use { c ->
        c.createStatement().use { s ->
            s.execute("set statement_timeout = 0")
            s.execute("set lock_timeout = 0")
            for (t in listOf("projects", "teams", "settings", "change_requests", "agents", "mcp_servers", "config", "directory_groups")) {
                s.execute("create table if not exists $t (id text primary key, doc jsonb not null)")
            }
            s.execute("create table if not exists users (id text primary key, email text unique not null, external_id text unique, doc jsonb not null)")
            s.execute("create table if not exists tokens (id text primary key, hash text unique not null, owner_kind text not null, owner_id text not null, doc jsonb not null)")
            s.execute("create index if not exists tokens_owner on tokens (owner_kind, owner_id)")
            s.execute("create sequence if not exists incident_number")
            s.execute("""create table if not exists incidents (
                id text primary key, number bigint unique not null, status text not null, severity text not null,
                team_ids text[] not null, reported_at timestamptz not null, search text not null, version bigint not null, doc jsonb not null)""")
            s.execute("create index if not exists incidents_teams on incidents using gin (team_ids)")
            s.execute("create index if not exists incidents_reported on incidents (reported_at)")
            s.execute("create index if not exists incidents_status on incidents (status, number desc)")
            s.execute("create table if not exists timeline (id text primary key, incident_id text not null, at timestamptz not null, doc jsonb not null)")
            s.execute("create index if not exists timeline_incident on timeline (incident_id, at)")
            s.execute("""create table if not exists alerts (
                id text primary key, fingerprint text not null, status text not null, severity text not null, team_id text not null,
                first_seen_at timestamptz not null, search text not null, version bigint not null, doc jsonb not null)""")
            s.execute("drop index if exists alerts_fp")
            s.execute("create index if not exists alerts_team_fp on alerts (team_id, fingerprint, first_seen_at desc)")
            openAlertsUnique(s)
            s.execute("create index if not exists alerts_order on alerts (first_seen_at desc, id desc)")
            s.execute("create index if not exists alerts_team on alerts (team_id, first_seen_at desc)")
            s.execute("create index if not exists alerts_status on alerts (status, team_id)")
            s.execute("""create table if not exists agent_runs (
                id text primary key, agent_id text not null, subject_id text not null, status text not null,
                created_at timestamptz not null, version bigint not null, doc jsonb not null)""")
            s.execute("create index if not exists runs_subject on agent_runs (subject_id)")
            s.execute("create index if not exists runs_queue on agent_runs (agent_id, status, created_at)")
            s.execute("create index if not exists runs_recent on agent_runs (created_at desc)")
            s.execute("create index if not exists users_teams on users using gin ((doc->'teams'))")
            s.execute("create index if not exists users_idp_groups on users using gin ((doc->'idpGroups'))")
            s.execute("create index if not exists users_scim_groups on users using gin ((doc->'scimGroups'))")
            s.execute("create index if not exists users_scim_external on users ((doc->>'scimExternalId'))")
            s.execute("create table if not exists schedules (id text primary key, team_id text not null, version bigint not null, doc jsonb not null)")
            s.execute("create index if not exists schedules_team on schedules (team_id)")
            s.execute("""create table if not exists schedule_overrides (
                id text primary key, schedule_id text not null, team_id text not null, user_id text not null,
                starts_at timestamptz not null, ends_at timestamptz not null, created_at timestamptz not null, doc jsonb not null)""")
            s.execute("create index if not exists overrides_schedule on schedule_overrides (schedule_id, ends_at)")
            s.execute("create index if not exists overrides_user on schedule_overrides (team_id, user_id, ends_at)")
            s.execute("create table if not exists escalation_policies (id text primary key, team_id text not null, version bigint not null, doc jsonb not null)")
            s.execute("create index if not exists escalation_policies_team on escalation_policies (team_id)")
            s.execute("create table if not exists runbooks (id text primary key, team_id text not null, version bigint not null, doc jsonb not null)")
            s.execute("create index if not exists runbooks_team on runbooks (team_id)")
            s.execute("""create table if not exists escalations (
                id text primary key, policy_id text not null, status text not null, next_at timestamptz, version bigint not null, doc jsonb not null)""")
            s.execute("create index if not exists escalations_due on escalations (next_at) where status = 'ACTIVE'")
            s.execute("create index if not exists escalations_policy on escalations (policy_id) where status = 'ACTIVE'")
        }
    }

    /** At most one open alert per team and fingerprint, so concurrent signals cannot open two. Older data with duplicates keeps working without it. */
    private fun openAlertsUnique(s: java.sql.Statement) {
        try {
            s.execute("create unique index if not exists alerts_open_fp on alerts (team_id, fingerprint) where status <> 'RESOLVED'")
        } catch (e: java.sql.SQLException) {
            if (e.sqlState != "23505") throw e
            java.util.logging.Logger.getLogger("mayday.store").severe("Open alerts share a fingerprint, so concurrent signals can open duplicates. " +
                "Resolve the duplicates (select team_id, fingerprint from alerts where status <> 'RESOLVED' group by 1, 2 having count(*) > 1) and restart.")
        }
    }

    // ---- helpers ----

    private fun <T> enc(ser: KSerializer<T>, v: T) = JSON.encodeToString(ser, v)
    private fun <T> dec(ser: KSerializer<T>, rs: ResultSet, col: String = "doc") = JSON.decodeFromString(ser, rs.getString(col))
    private fun ts(i: Instant) = Timestamp.from(i)

    private fun PreparedStatement.bind(vararg args: Any?): PreparedStatement {
        args.forEachIndexed { i, a ->
            when (a) {
                null -> setObject(i + 1, null)
                is Instant -> setTimestamp(i + 1, ts(a))
                is JsonDoc -> setObject(i + 1, a.json, java.sql.Types.OTHER)
                is Array<*> -> setArray(i + 1, connection.createArrayOf("text", a))
                else -> setObject(i + 1, a)
            }
        }
        return this
    }

    private class JsonDoc(val json: String)

    /** [map] runs inside the borrow: it must only copy column values. */
    private suspend fun <T> query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> = pool.withConnection { c ->
        c.prepareStatement(sql).use { ps -> ps.bind(*args).executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } } }
    }

    private suspend fun <T> reportQuery(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> = reports.withConnection { c ->
        c.prepareStatement(sql).use { ps -> ps.bind(*args).executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } } }
    }

    /** Raw documents inside the borrow, decoded after the release: decoding is CPU work that must not hold a connection. */
    private suspend fun <T> docs(ser: KSerializer<T>, sql: String, vararg args: Any?): List<T> =
        query(sql, *args) { it.getString("doc") }.map { JSON.decodeFromString(ser, it) }

    private suspend fun exec(sql: String, vararg args: Any?): Int = pool.withConnection { c -> c.prepareStatement(sql).use { it.bind(*args).executeUpdate() } }

    private suspend fun <T> stream(sql: String, args: List<Any?>, ser: KSerializer<T>, consumer: (T) -> Unit) = reports.withConnection { c ->
        c.autoCommit = false
        c.createStatement().use { it.execute("set local statement_timeout = '$REPORT_STATEMENT_TIMEOUT'") }
        c.prepareStatement(sql).use { ps ->
            ps.fetchSize = 1000
            ps.bind(*args.toTypedArray()).executeQuery().use { rs -> while (rs.next()) consumer(dec(ser, rs)) }
        }
        c.commit()
    }

    private inner class DocTable<T>(private val table: String, private val ser: KSerializer<T>) {
        suspend fun get(id: String) = docs(ser, "select doc from $table where id = ?", id).firstOrNull()
        suspend fun all() = docs(ser, "select doc from $table")
        suspend fun put(id: String, v: T) = exec("insert into $table (id, doc) values (?, ?) on conflict (id) do update set doc = excluded.doc", id, JsonDoc(enc(ser, v)))
        suspend fun delete(id: String) = exec("delete from $table where id = ?", id)
    }

    private val projectsT = DocTable("projects", Project.serializer())
    private val teamsT = DocTable("teams", Team.serializer())
    private val settingsT = DocTable("settings", SettingValue.serializer())
    private val requestsT = DocTable("change_requests", ChangeRequest.serializer())
    private val agentsT = DocTable("agents", AgentConfig.serializer())
    private val mcpT = DocTable("mcp_servers", McpServerConfig.serializer())
    private val configT = DocTable("config", JsonElement.serializer())

    val projects = object : ProjectRepository {
        override suspend fun get(id: String) = projectsT.get(id)
        override suspend fun bySlug(slug: String) = docs(Project.serializer(), "select doc from projects where doc->>'slug' = ?", slug).firstOrNull()
        override suspend fun list() = projectsT.all()
        override suspend fun save(project: Project) { projectsT.put(project.id, project) }
        override suspend fun delete(id: String) { projectsT.delete(id) }
    }

    val teams = object : TeamRepository {
        override suspend fun get(id: String) = teamsT.get(id)
        override suspend fun bySlug(slug: String) = docs(Team.serializer(), "select doc from teams where doc->>'slug' = ?", slug).firstOrNull()
        override suspend fun list() = teamsT.all()
        override suspend fun save(team: Team) { teamsT.put(team.id, team) }
        override suspend fun delete(id: String) { teamsT.delete(id) }
    }

    val users = object : UserRepository {
        private val ser = User.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from users where id = ?", id).firstOrNull()
        override suspend fun byEmail(email: String) = docs(ser, "select doc from users where email = ?", email.lowercase()).firstOrNull()
        override suspend fun byExternalId(externalId: String) = docs(ser, "select doc from users where external_id = ?", externalId).firstOrNull()
        override suspend fun count() = query("select count(*) from users") { it.getLong(1) }.first()
        override suspend fun withAgentAdmin() = docs(ser, "select doc from users where doc->>'allowAgentAdmin' = 'true'")
        override suspend fun byTeam(teamId: String) = docs(ser, "select doc from users where doc->'teams' ?? ?", teamId)
        override suspend fun byIds(ids: Collection<String>) =
            if (ids.isEmpty()) emptyList() else docs(ser, "select doc from users where id = any(?)", ids.toTypedArray())
        override suspend fun withGroups(keys: Set<String>) = if (keys.isEmpty()) emptyList() else {
            val arr = keys.toTypedArray()
            docs(ser, "select doc from users where doc->'idpGroups' ??| ? or doc->'scimGroups' ??| ?", arr, arr)
        }
        override suspend fun byScimExternalId(externalId: String) =
            docs(ser, "select doc from users where doc->>'scimExternalId' = ? limit 1", externalId).firstOrNull()
        override suspend fun list(query: String?, cursor: String?, limit: Int): Page<User> {
            val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { "%${it.replace("%", "")}%" }
            val rows = docs(ser,
                "select email, doc from users where (?::text is null or email > ?) and (?::text is null or email like ? or lower(doc->>'name') like ?) order by email limit ?",
                cursor, cursor, q, q, q, limit + 1,
            )
            return if (rows.size > limit) Page(rows.take(limit), rows[limit - 1].email) else Page(rows)
        }
        override suspend fun save(user: User) {
            try {
                exec("insert into users (id, email, external_id, doc) values (?, ?, ?, ?) on conflict (id) do update set email = excluded.email, external_id = excluded.external_id, doc = excluded.doc",
                    user.id, user.email, user.externalId, JsonDoc(enc(ser, user)))
            } catch (e: java.sql.SQLException) {
                if (e.sqlState == "23505") throw Conflict("A user with this email exists") else throw e
            }
        }
    }

    val tokens = object : TokenRepository {
        private val ser = ApiToken.serializer()
        override suspend fun byHash(hash: String) = docs(ser, "select doc from tokens where hash = ?", hash).firstOrNull()
        override suspend fun byOwner(kind: OwnerKind, ownerId: String) = docs(ser, "select doc from tokens where owner_kind = ? and owner_id = ?", kind.name, ownerId)
        override suspend fun get(id: String) = docs(ser, "select doc from tokens where id = ?", id).firstOrNull()
        override suspend fun save(token: ApiToken) {
            exec("insert into tokens (id, hash, owner_kind, owner_id, doc) values (?, ?, ?, ?, ?) on conflict (id) do update set doc = excluded.doc",
                token.id, token.hash, token.ownerKind.name, token.ownerId, JsonDoc(enc(ser, token)))
        }
        override suspend fun delete(id: String) { exec("delete from tokens where id = ?", id) }
    }

    val settings = object : SettingRepository {
        override suspend fun all() = settingsT.all()
        override suspend fun save(value: SettingValue) { settingsT.put(value.id, value) }
        override suspend fun delete(id: String) { settingsT.delete(id) }
    }

    val changeRequests = object : ChangeRequestRepository {
        override suspend fun get(id: String) = requestsT.get(id)
        override suspend fun list(status: ChangeRequestStatus?) =
            if (status == null) requestsT.all() else docs(ChangeRequest.serializer(), "select doc from change_requests where doc->>'status' = ?", status.name)
        override suspend fun save(request: ChangeRequest) { requestsT.put(request.id, request) }
    }

    private fun incidentWhere(f: IncidentFilter, args: MutableList<Any?>): String {
        val w = mutableListOf("true")
        if (f.statuses.isNotEmpty()) { w += "status = any(?)"; args.add(f.statuses.map { it.name }.toTypedArray()) }
        if (f.severities.isNotEmpty()) { w += "severity = any(?)"; args.add(f.severities.map { it.name }.toTypedArray()) }
        if (f.teamIds.isNotEmpty()) { w += "team_ids && ?"; args.add(f.teamIds.toTypedArray()) }
        f.from?.let { w += "reported_at >= ?"; args += it }
        f.to?.let { w += "reported_at < ?"; args += it }
        f.query?.trim()?.takeIf { it.isNotEmpty() }?.let { w += "search like ?"; args += "%${it.lowercase().replace("%", "")}%" }
        return w.joinToString(" and ")
    }

    val incidents = object : IncidentRepository {
        private val ser = Incident.serializer()
        override suspend fun nextNumber() = query("select nextval('incident_number')") { it.getLong(1) }.first()
        override suspend fun get(id: String) = docs(ser, "select doc from incidents where id = ?", id).firstOrNull()
        override suspend fun byNumber(number: Long) = docs(ser, "select doc from incidents where number = ?", number).firstOrNull()

        override suspend fun save(incident: Incident, expectedVersion: Long?) {
            val doc = JsonDoc(enc(ser, incident))
            val search = "${incident.key} ${incident.title}".lowercase()
            if (expectedVersion == null) {
                try {
                    exec("insert into incidents (id, number, status, severity, team_ids, reported_at, search, version, doc) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        incident.id, incident.number, incident.status.name, incident.severity.name, incident.teamIds.toTypedArray(), incident.reportedAt, search, incident.version, doc)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Incident exists") else throw e
                }
            } else {
                val n = exec("update incidents set status = ?, severity = ?, team_ids = ?, search = ?, version = ?, doc = ? where id = ? and version = ?",
                    incident.status.name, incident.severity.name, incident.teamIds.toTypedArray(), search, incident.version, doc, incident.id, expectedVersion)
                if (n == 0) throw Conflict("The incident changed. Reload and try again.")
            }
        }

        override suspend fun list(filter: IncidentFilter, cursor: String?, limit: Int): Page<Incident> {
            val args = mutableListOf<Any?>()
            var where = incidentWhere(filter, args)
            cursor?.toLongOrNull()?.let { where += " and number < ?"; args += it }
            args += limit + 1
            val rows = docs(ser, "select doc from incidents where $where order by number desc limit ?", *args.toTypedArray())
            return if (rows.size > limit) Page(rows.take(limit), rows[limit - 1].number.toString()) else Page(rows)
        }

        override suspend fun scan(filter: IncidentFilter, consumer: (Incident) -> Unit) {
            val args = mutableListOf<Any?>()
            stream("select doc from incidents where ${incidentWhere(filter, args)} order by number desc", args, ser, consumer)
        }
    }

    val timeline = object : TimelineRepository {
        private val ser = TimelineEntry.serializer()
        override suspend fun append(entry: TimelineEntry) { exec("insert into timeline (id, incident_id, at, doc) values (?, ?, ?, ?)", entry.id, entry.incidentId, entry.at, JsonDoc(enc(ser, entry))) }
        override suspend fun list(incidentId: String) = docs(ser, "select doc from timeline where incident_id = ? order by at, id", incidentId)
    }

    private fun alertWhere(f: AlertFilter, args: MutableList<Any?>): String {
        val w = mutableListOf("true")
        if (f.statuses.isNotEmpty()) { w += "status = any(?)"; args.add(f.statuses.map { it.name }.toTypedArray()) }
        if (f.severities.isNotEmpty()) { w += "severity = any(?)"; args.add(f.severities.map { it.name }.toTypedArray()) }
        if (f.teamIds.isNotEmpty()) { w += "team_id = any(?)"; args.add(f.teamIds.toTypedArray()) }
        f.from?.let { w += "first_seen_at >= ?"; args += it }
        f.to?.let { w += "first_seen_at < ?"; args += it }
        f.query?.trim()?.takeIf { it.isNotEmpty() }?.let { w += "search like ?"; args += "%${it.lowercase().replace("%", "")}%" }
        return w.joinToString(" and ")
    }

    val alerts = object : AlertRepository {
        private val ser = Alert.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from alerts where id = ?", id).firstOrNull()
        override suspend fun latestByFingerprint(teamId: String, fingerprint: String) =
            docs(ser, "select doc from alerts where team_id = ? and fingerprint = ? order by first_seen_at desc limit 1", teamId, fingerprint).firstOrNull()

        override suspend fun save(alert: Alert, expectedVersion: Long?) {
            val doc = JsonDoc(enc(ser, alert))
            if (expectedVersion == null) {
                try {
                    exec("insert into alerts (id, fingerprint, status, severity, team_id, first_seen_at, search, version, doc) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        alert.id, alert.fingerprint, alert.status.name, alert.severity.name, alert.teamId, alert.firstSeenAt, alert.title.lowercase(), alert.version, doc)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Alert exists") else throw e
                }
            } else {
                val n = try {
                    exec("update alerts set status = ?, severity = ?, version = ?, doc = ? where id = ? and version = ?",
                        alert.status.name, alert.severity.name, alert.version, doc, alert.id, expectedVersion)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Another alert with this fingerprint is open") else throw e
                }
                if (n == 0) throw Conflict("The alert changed. Reload and try again.")
            }
        }

        override suspend fun list(filter: AlertFilter, cursor: String?, limit: Int): Page<Alert> {
            val args = mutableListOf<Any?>()
            var where = alertWhere(filter, args)
            if (cursor != null) {
                val at = runCatching { Instant.parse(cursor.substringBefore('|')) }.getOrNull()
                if (at != null) { where += " and (first_seen_at, id) < (?, ?)"; args += at; args += cursor.substringAfter('|') }
            }
            args += limit + 1
            val rows = docs(ser, "select doc from alerts where $where order by first_seen_at desc, id desc limit ?", *args.toTypedArray())
            return if (rows.size > limit) Page(rows.take(limit), "${rows[limit - 1].firstSeenAt}|${rows[limit - 1].id}") else Page(rows)
        }

        override suspend fun count(filter: AlertFilter): Long {
            val args = mutableListOf<Any?>()
            val where = alertWhere(filter, args)
            return query("select count(*) from alerts where $where", *args.toTypedArray()) { it.getLong(1) }.first()
        }

        override suspend fun counts(filter: AlertFilter): List<mayday.alerting.AlertCount> {
            val args = mutableListOf<Any?>()
            val where = alertWhere(filter, args)
            return reportQuery("""select team_id, (first_seen_at at time zone 'UTC')::date as day, count(*), count(*) filter (where doc->>'incidentId' is not null)
                from alerts where $where group by 1, 2""", *args.toTypedArray()) {
                mayday.alerting.AlertCount(it.getString(1), it.getObject(2, java.time.LocalDate::class.java), it.getInt(3), it.getInt(4))
            }
        }
    }

    val agents = object : AgentRepository {
        override suspend fun get(id: String) = agentsT.get(id)
        override suspend fun list() = agentsT.all()
        override suspend fun save(agent: AgentConfig) { agentsT.put(agent.id, agent) }
        override suspend fun delete(id: String) { agentsT.delete(id) }
    }

    val runs = object : RunRepository {
        private val ser = AgentRun.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from agent_runs where id = ?", id).firstOrNull()

        override suspend fun save(run: AgentRun, expectedVersion: Long?) {
            val doc = JsonDoc(enc(ser, run))
            if (expectedVersion == null) {
                try {
                    exec("insert into agent_runs (id, agent_id, subject_id, status, created_at, version, doc) values (?, ?, ?, ?, ?, ?, ?)",
                        run.id, run.agentId, run.subjectId, run.status.name, run.createdAt, run.version, doc)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Run exists") else throw e
                }
            } else {
                val n = exec("update agent_runs set status = ?, version = ?, doc = ? where id = ? and version = ?", run.status.name, run.version, doc, run.id, expectedVersion)
                if (n == 0) throw Conflict("The run changed")
            }
        }

        override suspend fun bySubject(subjectId: String) = docs(ser, "select doc from agent_runs where subject_id = ?", subjectId)
        override suspend fun recent(limit: Int) = docs(ser, "select doc from agent_runs order by created_at desc limit ?", limit)
        override suspend fun active() = docs(ser, "select doc from agent_runs where status in ('QUEUED','DISPATCHED','RUNNING')")

        override suspend fun claim(agentId: String, limit: Int, at: Instant): List<AgentRun> = pool.withConnection { c ->
            c.autoCommit = false
            val claimed = c.prepareStatement(
                "select doc from agent_runs where agent_id = ? and status = 'QUEUED' order by created_at limit ? for update skip locked",
            ).use { ps -> ps.bind(agentId, limit).executeQuery().use { rs -> buildList { while (rs.next()) add(dec(ser, rs)) } } }
                .map { it.copy(status = RunStatus.DISPATCHED, startedAt = at, version = it.version + 1) }
            c.prepareStatement("update agent_runs set status = ?, version = ?, doc = ? where id = ?").use { ps ->
                claimed.forEach { r -> ps.bind(r.status.name, r.version, JsonDoc(enc(ser, r)), r.id); ps.addBatch() }
                if (claimed.isNotEmpty()) ps.executeBatch()
            }
            c.commit()
            claimed
        }
    }

    val mcpServers = object : McpServerRepository {
        override suspend fun get(id: String) = mcpT.get(id)
        override suspend fun list() = mcpT.all()
        override suspend fun save(server: McpServerConfig) { mcpT.put(server.id, server) }
        override suspend fun delete(id: String) { mcpT.delete(id) }
    }

    val schedules = object : ScheduleRepository {
        private val ser = Schedule.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from schedules where id = ?", id).firstOrNull()
        override suspend fun byTeam(teamId: String) = docs(ser, "select doc from schedules where team_id = ?", teamId)
        override suspend fun list() = docs(ser, "select doc from schedules")
        override suspend fun delete(id: String) { exec("delete from schedules where id = ?", id) }
        override suspend fun save(schedule: Schedule, expectedVersion: Long?) {
            val doc = JsonDoc(enc(ser, schedule))
            if (expectedVersion == null) {
                try {
                    exec("insert into schedules (id, team_id, version, doc) values (?, ?, ?, ?)", schedule.id, schedule.teamId, schedule.version, doc)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Schedule exists") else throw e
                }
            } else {
                val n = exec("update schedules set version = ?, doc = ? where id = ? and version = ?", schedule.version, doc, schedule.id, expectedVersion)
                if (n == 0) throw Conflict("The schedule changed. Reload and try again.")
            }
        }
    }

    val overrides = object : OverrideRepository {
        private val ser = ScheduleOverride.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from schedule_overrides where id = ?", id).firstOrNull()
        override suspend fun save(override: ScheduleOverride) {
            exec("""insert into schedule_overrides (id, schedule_id, team_id, user_id, starts_at, ends_at, created_at, doc) values (?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (id) do update set starts_at = excluded.starts_at, ends_at = excluded.ends_at, doc = excluded.doc""",
                override.id, override.scheduleId, override.teamId, override.userId, override.startsAt, override.endsAt, override.createdAt, JsonDoc(enc(ser, override)))
        }
        override suspend fun delete(id: String) { exec("delete from schedule_overrides where id = ?", id) }
        override suspend fun overlapping(scheduleId: String, from: Instant, to: Instant) = docs(ser,
            "select doc from schedule_overrides where schedule_id = ? and ends_at > ? and starts_at < ? order by created_at, id", scheduleId, from, to,
        )
        override suspend fun endingAfter(teamId: String, userId: String, after: Instant) = docs(ser,
            "select doc from schedule_overrides where team_id = ? and user_id = ? and ends_at > ?", teamId, userId, after,
        )
        override suspend fun deleteBySchedule(scheduleId: String) { exec("delete from schedule_overrides where schedule_id = ?", scheduleId) }
    }

    val escalationPolicies = object : EscalationPolicyRepository {
        private val ser = EscalationPolicy.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from escalation_policies where id = ?", id).firstOrNull()
        override suspend fun byTeam(teamId: String) = docs(ser, "select doc from escalation_policies where team_id = ?", teamId)
        override suspend fun delete(id: String) { exec("delete from escalation_policies where id = ?", id) }
        override suspend fun save(policy: EscalationPolicy, expectedVersion: Long?) {
            val doc = JsonDoc(enc(ser, policy))
            if (expectedVersion == null) {
                try {
                    exec("insert into escalation_policies (id, team_id, version, doc) values (?, ?, ?, ?)", policy.id, policy.teamId, policy.version, doc)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Escalation policy exists") else throw e
                }
            } else {
                val n = exec("update escalation_policies set version = ?, doc = ? where id = ? and version = ?", policy.version, doc, policy.id, expectedVersion)
                if (n == 0) throw Conflict("The escalation policy changed. Reload and try again.")
            }
        }
    }

    val runbooks = object : RunbookRepository {
        private val ser = Runbook.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from runbooks where id = ?", id).firstOrNull()
        override suspend fun byTeam(teamId: String) = docs(ser, "select doc from runbooks where team_id = ?", teamId)
        override suspend fun delete(id: String) { exec("delete from runbooks where id = ?", id) }
        override suspend fun save(runbook: Runbook, expectedVersion: Long?) {
            val doc = JsonDoc(enc(ser, runbook))
            if (expectedVersion == null) {
                try {
                    exec("insert into runbooks (id, team_id, version, doc) values (?, ?, ?, ?)", runbook.id, runbook.teamId, runbook.version, doc)
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState == "23505") throw Conflict("Runbook exists") else throw e
                }
            } else {
                val n = exec("update runbooks set version = ?, doc = ? where id = ? and version = ?", runbook.version, doc, runbook.id, expectedVersion)
                if (n == 0) throw Conflict("The runbook changed. Reload and try again.")
            }
        }
    }

    val escalations = object : EscalationRepository {
        private val ser = Escalation.serializer()
        override suspend fun get(id: String) = docs(ser, "select doc from escalations where id = ?", id).firstOrNull()
        override suspend fun save(escalation: Escalation, expectedVersion: Long?) {
            val e = escalation
            val doc = JsonDoc(enc(ser, e))
            if (expectedVersion == null) {
                try {
                    exec("insert into escalations (id, policy_id, status, next_at, version, doc) values (?, ?, ?, ?, ?, ?)",
                        e.id, e.policyId, e.status.name, e.nextAt, e.version, doc)
                } catch (x: java.sql.SQLException) {
                    if (x.sqlState == "23505") throw Conflict("Escalation exists") else throw x
                }
            } else {
                val n = exec("update escalations set policy_id = ?, status = ?, next_at = ?, version = ?, doc = ? where id = ? and version = ?",
                    e.policyId, e.status.name, e.nextAt, e.version, doc, e.id, expectedVersion)
                if (n == 0) throw Conflict("The escalation changed")
            }
        }
        override suspend fun claimDue(at: Instant, limit: Int, lease: java.time.Duration): List<Escalation> = pool.withConnection { c ->
            c.autoCommit = false
            val claimed = c.prepareStatement(
                "select doc from escalations where status = 'ACTIVE' and next_at <= ? order by next_at, id limit ? for update skip locked",
            ).use { ps -> ps.bind(at, limit).executeQuery().use { rs -> buildList { while (rs.next()) add(dec(ser, rs)) } } }
                .map { it.copy(nextAt = at.plus(lease), version = it.version + 1) }
            c.prepareStatement("update escalations set next_at = ?, version = ?, doc = ? where id = ?").use { ps ->
                claimed.forEach { e -> ps.bind(e.nextAt, e.version, JsonDoc(enc(ser, e)), e.id); ps.addBatch() }
                if (claimed.isNotEmpty()) ps.executeBatch()
            }
            c.commit()
            claimed
        }
        override suspend fun activeByPolicy(policyId: String) =
            docs(ser, "select doc from escalations where policy_id = ? and status = 'ACTIVE'", policyId)
    }

    private val groupsT = DocTable("directory_groups", DirectoryGroup.serializer())

    val groups = object : GroupRepository {
        override suspend fun get(id: String) = groupsT.get(id)
        override suspend fun list() = groupsT.all()
        override suspend fun save(group: DirectoryGroup) { groupsT.put(group.id, group) }
        override suspend fun delete(id: String) { groupsT.delete(id) }
    }

    val config = object : ConfigRepository {
        override suspend fun llm() = configT.get("llm")?.let { JSON.decodeFromJsonElement(LlmConfig.serializer(), it) }
        override suspend fun saveLlm(config: LlmConfig) { configT.put("llm", JSON.encodeToJsonElement(LlmConfig.serializer(), config)) }
    }
}
