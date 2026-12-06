package acme.shop

import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/**
 * The past of Acme Shop in Mayday: about 60 days of closed incidents with the alerts that opened them and their timelines, and
 * resolved alerts that opened no incident. Written with plain SQL directly into Mayday's normalized PostgreSQL tables (Mayday does
 * not take in past data). Every reference points to a row: teams and the admin of Mayday's demo data.
 *
 * Idempotent: every row has a fixed id ([stableId]) and all rows go in one transaction. When the first incident of the history is
 * there, the history is complete and nothing is written. Needs Mayday's schema and the teams of Mayday's demo data
 * (checkout, billing, sre, identity); it waits for them, because Mayday creates them when it starts.
 */
class History(
    private val connection: () -> Connection,
    private val rnd: Random = Random(7),
) {
    data class Result(
        val written: Boolean,
        val incidents: Int,
        val alerts: Int,
        val timeline: Int,
    )

    private class Team(
        val id: String,
        val alertLabel: String,
    )

    private val titles =
        listOf(
            "Card payments fail at checkout" to "checkout",
            "Invoices are sent 40 minutes late" to "billing",
            "Slow pages behind the edge load balancer" to "sre",
            "Sign-in fails for SSO users in the EU" to "identity",
            "Payment webhooks pile up" to "billing",
            "Kafka brokers run out of disk" to "sre",
            "Cart service runs out of memory after a deploy" to "checkout",
            "Mobile app cannot refresh tokens" to "identity",
            "Search returns stale results" to "checkout",
            "Refunds stay pending" to "billing",
        )
    private val causes =
        mapOf(
            "checkout" to listOf("checkout-api" to "CheckoutHighErrorRate", "cart" to "CartLatencyHigh", "search" to "SearchIndexLag"),
            "billing" to listOf("billing-worker" to "InvoiceQueueBacklog", "payments-gateway" to "PaymentProviderErrors"),
            "sre" to listOf("edge-lb" to "EdgeLatencyHigh", "kafka" to "KafkaDiskUsageHigh"),
            "identity" to listOf("identity" to "LoginFailuresHigh", "identity" to "TokenRefreshErrors"),
        )
    private val sources = listOf("grafana", "grafana", "grafana", "sentry", "cloudwatch")
    private val severities = listOf("SEV1", "SEV2", "SEV2", "SEV3", "SEV3", "SEV3", "SEV4")

    /** Waits up to [wait] for Mayday's schema and teams, then writes the history unless it is there. */
    fun write(
        wait: Duration = Duration.ofMinutes(3),
        now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS),
    ): Result {
        val deadline = System.nanoTime() + wait.toNanos()
        while (true) {
            val missing = runCatching { connection().use { missing(it) } }.getOrElse { "database: ${it.message}" }
            if (missing == null) break
            if (System.nanoTime() >
                deadline
            ) {
                throw IllegalStateException("Mayday is not ready: $missing. Start Mayday with MAYDAY_DEMO=true first.")
            }
            Thread.sleep(2000)
        }
        connection().use { c ->
            c.autoCommit = false
            try {
                if (exists(c, "incidents", stableId("incident:0"))) {
                    c.rollback()
                    return Result(false, 0, 0, 0)
                }
                val r = insert(c, now)
                c.commit()
                return r
            } catch (e: Exception) {
                c.rollback()
                throw e
            }
        }
    }

    /** What Mayday has not created yet, or null when the schema and the demo teams are there. */
    private fun missing(c: Connection): String? {
        for (t in listOf("teams", "users", "incidents", "alerts", "alert_teams", "activity")) {
            c.prepareStatement("select to_regclass(?)").use { st ->
                st.setString(1, t)
                st.executeQuery().use { rs ->
                    rs.next()
                    if (rs.getString(1) ==
                        null
                    ) {
                        return "table $t"
                    }
                }
            }
        }
        val have = teams(c).map { it.alertLabel }.toSet()
        return (causes.keys - have).takeIf { it.isNotEmpty() }?.let { "teams ${it.joinToString()}" }
    }

    private fun teams(c: Connection): List<Team> =
        c.createStatement().use { st ->
            st.executeQuery("select id, alert_label from teams").use { rs ->
                buildList { while (rs.next()) add(Team(rs.getString(1), rs.getString(2))) }
            }
        }

    private fun exists(
        c: Connection,
        table: String,
        id: String,
    ): Boolean =
        c.prepareStatement("select 1 from $table where id = ?::uuid").use { st ->
            st.setString(1, id)
            st.executeQuery().use { it.next() }
        }

    private fun exec(
        c: Connection,
        sql: String,
        vararg args: Any?,
    ) = c.prepareStatement(sql).use { st ->
        args.forEachIndexed { i, a -> if (a is Instant) st.setTimestamp(i + 1, Timestamp.from(a)) else st.setObject(i + 1, a) }
        st.executeUpdate()
    }

    private fun labels(
        c: Connection,
        table: String,
        owner: String,
        id: String,
        values: Map<String, String>,
    ) = values.forEach { (k, v) ->
        exec(c, "insert into $table ($owner, key, value) values (?::uuid, ?, ?) on conflict do nothing", id, k, v)
    }

    private fun insert(
        c: Connection,
        now: Instant,
    ): Result {
        val team = teams(c).associateBy { it.alertLabel }
        val admin =
            c.prepareStatement("select id from users where email = ?").use { st ->
                st.setString(1, "admin@example.com")
                st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
        val prefix =
            c.createStatement().use { st ->
                st.executeQuery("select value from settings where scope = 'ORG' and key = 'incident.key_prefix'").use { rs ->
                    if (rs.next()) rs.getString(1) else "INC"
                }
            }
        var incidents = 0
        var alerts = 0
        var timeline = 0

        fun alertRow(
            id: String,
            alertLabel: String,
            service: String,
            rule: String,
            severity: String,
            from: Instant,
            to: Instant,
            count: Long,
            incidentId: String?,
            source: String,
        ) {
            val acknowledger = admin.takeIf { incidentId != null }
            exec(
                c,
                """insert into alerts (id, fingerprint, source, title, description, severity, status, team_key, incident_id, first_seen_at, last_seen_at, count,
                    acknowledged_by_kind, acknowledged_by_user_id, resolved_at, resolved_by_kind, resolved_by_ref, resolved_by_name, version)
                values (?::uuid, ?, ?, ?, ?, ?, 'RESOLVED', ?, ?::uuid, ?, ?, ?, ?, ?::uuid, ?, 'SYSTEM', 'system', 'Mayday', 1) on conflict (id) do nothing""",
                id,
                "acme-history-$rule-$service",
                source,
                "$rule on $service",
                "Rule $rule fired for $service.",
                severity,
                team.getValue(alertLabel).id.replace("-", ""),
                incidentId,
                from,
                to,
                count,
                acknowledger?.let { "USER" },
                acknowledger,
                to,
            )
            exec(
                c,
                "insert into alert_teams (alert_id, team_id, ordinal) values (?::uuid, ?::uuid, 0) on conflict do nothing",
                id,
                team.getValue(alertLabel).id,
            )
            labels(c, "alert_labels", "alert_id", id, mapOf("app" to "acme-shop", "service" to service, "alertname" to rule))
            alerts++
        }

        fun timelineRow(
            id: String,
            incidentId: String,
            at: Instant,
            kind: String,
            text: String,
        ) {
            exec(
                c,
                """insert into activity (id, subject_type, subject_id, at, kind, actor_kind, actor_ref, actor_name, text)
                values (?::uuid, 'INCIDENT', ?::uuid, ?, ?, 'SYSTEM', 'system', 'Mayday', ?) on conflict (id) do nothing""",
                id,
                incidentId,
                at,
                kind,
                text,
            )
            timeline++
        }

        val history =
            (0 until 30)
                .map { i ->
                    val (title, alertLabel) = titles[i % titles.size]
                    Triple(title, alertLabel, severities[rnd.nextInt(severities.size)]) to
                        now.minus(Duration.ofHours(rnd.nextLong(8, 24 * 60)))
                }.sortedBy { it.second }
        for ((index, entry) in history.withIndex()) {
            val (t, start) = entry
            val (title, alertLabel, severity) = t
            val id = stableId("incident:$index")
            val (service, rule) = causes.getValue(alertLabel).let { it[rnd.nextInt(it.size)] }
            val discovered = start.plus(Duration.ofMinutes(rnd.nextLong(1, 20)))
            val reported = discovered.plus(Duration.ofMinutes(rnd.nextLong(1, 8)))
            val ack = reported.plus(Duration.ofMinutes(rnd.nextLong(1, 12)))
            val resolved = ack.plus(Duration.ofMinutes(rnd.nextLong(15, 360)))
            val required = severity in setOf("SEV1", "SEV2")
            val published = required && rnd.nextInt(3) > 0
            val number =
                c.createStatement().use { st ->
                    st.executeQuery("select nextval('incident_number')").use { rs ->
                        rs.next()
                        rs.getLong(1)
                    }
                }
            exec(
                c,
                """insert into incidents (id, key_prefix, number, title, description, severity, status, commander_id, impact_started_at, impact_ended_at,
                    discovered_at, reported_at, acknowledged_at, resolved_at, postmortem_required, postmortem_due_at, resolution_notes,
                    created_by_kind, created_by_ref, created_by_name, created_at, updated_at, version)
                values (?::uuid, ?, ?, ?, ?, ?, 'CLOSED', ?::uuid, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'SYSTEM', 'system', 'Mayday', ?, ?, 1) on conflict (id) do nothing""",
                id,
                prefix,
                number,
                title,
                "Customers of Acme Shop saw the problem. The on-call engineer confirmed it on the dashboards.",
                severity,
                admin,
                start,
                resolved,
                discovered,
                reported,
                ack,
                resolved,
                required,
                if (required) resolved.plus(Duration.ofDays(7)) else null,
                "We rolled back the change to $service.",
                reported,
                resolved,
            )
            exec(
                c,
                "insert into incident_teams (incident_id, team_id, ordinal) values (?::uuid, ?::uuid, 0) on conflict do nothing",
                id,
                team.getValue(alertLabel).id,
            )
            labels(c, "incident_labels", "incident_id", id, mapOf("app" to "acme-shop", "service" to service))
            if (published) {
                exec(
                    c,
                    """insert into postmortems (incident_id, status, summary, impact, root_cause, detection, resolution, lessons)
                    values (?::uuid, 'PUBLISHED', ?, ?, ?, ?, ?, ?) on conflict do nothing""",
                    id,
                    "$title for part of the customers.",
                    "Some requests to $service failed.",
                    "A change reduced the capacity of $service.",
                    "The rule $rule fired.",
                    "We rolled back the change.",
                    "Add a canary stage for $service.",
                )
                exec(
                    c,
                    "insert into postmortem_action_items (incident_id, ordinal, text, owner, done) values (?::uuid, 0, ?, ?, false) on conflict do nothing",
                    id,
                    "Add a canary stage for $service",
                    "Team $alertLabel",
                )
            }
            repeat(rnd.nextInt(1, 4)) { k ->
                alertRow(
                    stableId("incident:$index:alert:$k"),
                    alertLabel,
                    service,
                    if (k ==
                        0
                    ) {
                        rule
                    } else {
                        "${rule}Secondary"
                    },
                    severity,
                    start.plus(Duration.ofMinutes(k.toLong())),
                    resolved,
                    rnd.nextLong(1, 40),
                    id,
                    sources[rnd.nextInt(sources.size)],
                )
            }
            timelineRow(stableId("incident:$index:tl:alert"), id, start, "ALERT", "Alert from acme-shop: $rule on $service")
            timelineRow(stableId("incident:$index:tl:declared"), id, reported, "STATUS", "Incident declared as $severity.")
            timelineRow(stableId("incident:$index:tl:resolved"), id, resolved, "STATUS", "Status changed from MONITORING to RESOLVED.")
            incidents++
        }
        repeat(120) { i ->
            val alertLabel = causes.keys.elementAt(rnd.nextInt(causes.size))
            val (service, rule) = causes.getValue(alertLabel).let { it[rnd.nextInt(it.size)] }
            val from = now.minus(Duration.ofMinutes(rnd.nextLong(30, 60L * 24 * 60)))
            alertRow(
                stableId("noise:$i"),
                alertLabel,
                service,
                rule,
                listOf("SEV3", "SEV4", "SEV4", "SEV5")[rnd.nextInt(4)],
                from,
                from.plus(Duration.ofMinutes(rnd.nextLong(2, 45))),
                rnd.nextLong(1, 6),
                null,
                sources[rnd.nextInt(sources.size)],
            )
        }
        return Result(true, incidents, alerts, timeline)
    }

    companion object {
        /** A fixed id for a history row: the same [key] gives the same id in every run. Mayday ids are 32 hex characters. */
        fun stableId(key: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest("acme-shop/$key".toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(32)

        fun main(env: Map<String, String> = System.getenv()): Int {
            val url =
                env["ACME_DATABASE_URL"]?.trim().orEmpty().ifEmpty {
                    System.err.println("acme-shop history: set ACME_DATABASE_URL")
                    return 2
                }
            val jdbc = if (url.startsWith("jdbc:")) url else "jdbc:$url"
            val r = History({ DriverManager.getConnection(jdbc, env["ACME_DATABASE_USER"], env["ACME_DATABASE_PASSWORD"]) }).write()
            println(
                if (r.written) {
                    "acme-shop history: wrote ${r.incidents} incidents, ${r.alerts} alerts, ${r.timeline} timeline entries"
                } else {
                    "acme-shop history: complete, nothing written"
                },
            )
            return 0
        }
    }
}
