package acme.shop

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
 * resolved alerts that opened no incident. Written with plain SQL directly into Mayday's PostgreSQL tables (Mayday does not take in
 * past data), in Mayday's row format: a JSON document plus the indexed columns.
 *
 * Idempotent: every row has a fixed id ([stableId]) and all rows go in one transaction. When the first incident of the history is
 * there, the history is complete and nothing is written. Needs Mayday's schema and the teams of Mayday's demo data
 * (checkout, billing, sre, identity); it waits for them, because Mayday creates them when it starts.
 */
class History(private val connection: () -> Connection, private val rnd: Random = Random(7)) {
    data class Result(val written: Boolean, val incidents: Int, val alerts: Int, val timeline: Int)

    private class Team(val id: String, val slug: String)

    private val titles = listOf(
        "Card payments fail at checkout" to "checkout", "Invoices are sent 40 minutes late" to "billing",
        "Slow pages behind the edge load balancer" to "sre", "Sign-in fails for SSO users in the EU" to "identity",
        "Payment webhooks pile up" to "billing", "Kafka brokers run out of disk" to "sre",
        "Cart service runs out of memory after a deploy" to "checkout", "Mobile app cannot refresh tokens" to "identity",
        "Search returns stale results" to "checkout", "Refunds stay pending" to "billing",
    )
    private val causes = mapOf(
        "checkout" to listOf("checkout-api" to "CheckoutHighErrorRate", "cart" to "CartLatencyHigh", "search" to "SearchIndexLag"),
        "billing" to listOf("billing-worker" to "InvoiceQueueBacklog", "payments-gateway" to "PaymentProviderErrors"),
        "sre" to listOf("edge-lb" to "EdgeLatencyHigh", "kafka" to "KafkaDiskUsageHigh"),
        "identity" to listOf("identity" to "LoginFailuresHigh", "identity" to "TokenRefreshErrors"),
    )
    private val sources = listOf("grafana", "grafana", "grafana", "sentry", "cloudwatch")
    private val severities = listOf("SEV1", "SEV2", "SEV2", "SEV3", "SEV3", "SEV3", "SEV4")

    /** Waits up to [wait] for Mayday's schema and teams, then writes the history unless it is there. */
    fun write(wait: Duration = Duration.ofMinutes(3), now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)): Result {
        val deadline = System.nanoTime() + wait.toNanos()
        while (true) {
            val missing = runCatching { connection().use { missing(it) } }.getOrElse { "database: ${it.message}" }
            if (missing == null) break
            if (System.nanoTime() > deadline) throw IllegalStateException("Mayday is not ready: $missing. Start Mayday with MAYDAY_DEMO=true first.")
            Thread.sleep(2000)
        }
        connection().use { c ->
            c.autoCommit = false
            try {
                if (exists(c, "incidents", stableId("incident:0"))) { c.rollback(); return Result(false, 0, 0, 0) }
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
        for (t in listOf("teams", "users", "incidents", "alerts", "timeline")) {
            c.prepareStatement("select to_regclass(?)").use { st -> st.setString(1, t); st.executeQuery().use { rs -> rs.next(); if (rs.getString(1) == null) return "table $t" } }
        }
        val have = teams(c).map { it.slug }.toSet()
        return (causes.keys - have).takeIf { it.isNotEmpty() }?.let { "teams ${it.joinToString()}" }
    }

    private fun teams(c: Connection): List<Team> = c.createStatement().use { st ->
        st.executeQuery("select id, doc->>'slug' from teams").use { rs -> buildList { while (rs.next()) add(Team(rs.getString(1), rs.getString(2))) } }
    }

    private fun exists(c: Connection, table: String, id: String): Boolean =
        c.prepareStatement("select 1 from $table where id = ?").use { st -> st.setString(1, id); st.executeQuery().use { it.next() } }

    private fun JsonObjectBuilder.actor(kind: String, id: String, name: String) = putJsonObject("actor") { put("kind", kind); put("id", id); put("name", name) }

    private fun insert(c: Connection, now: Instant): Result {
        val team = teams(c).associateBy { it.slug }
        val admin = c.prepareStatement("select id, doc->>'name' from users where email = ?").use { st ->
            st.setString(1, "admin@example.com"); st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) to rs.getString(2) else null }
        }
        var incidents = 0; var alerts = 0; var timeline = 0

        fun alertRow(id: String, slug: String, service: String, rule: String, severity: String, from: Instant, to: Instant, count: Long, incidentId: String?, source: String) {
            val title = "$rule on $service"
            val doc = buildJsonObject {
                put("id", id); put("fingerprint", "acme-history-$rule-$service"); put("source", source); put("title", title)
                put("description", "Rule $rule fired for $service."); put("severity", severity); put("status", "RESOLVED"); put("teamId", team.getValue(slug).id)
                putJsonObject("labels") { put("app", "acme-shop"); put("service", service); put("alertname", rule) }
                incidentId?.let { put("incidentId", it) }
                put("firstSeenAt", from.toString()); put("lastSeenAt", to.toString()); put("count", count)
                if (incidentId != null && admin != null) putJsonObject("acknowledgedBy") { put("kind", "USER"); put("id", admin.first); put("name", admin.second) }
                put("resolvedAt", to.toString())
                putJsonObject("resolvedBy") { put("kind", "SYSTEM"); put("id", "system"); put("name", "Mayday") }
                putJsonArray("updates") {}; put("version", 1)
            }
            c.prepareStatement("insert into alerts (id, fingerprint, status, severity, team_id, first_seen_at, search, version, doc) values (?, ?, 'RESOLVED', ?, ?, ?, ?, 1, ?::jsonb) on conflict (id) do nothing").use { st ->
                st.setString(1, id); st.setString(2, "acme-history-$rule-$service"); st.setString(3, severity); st.setString(4, team.getValue(slug).id)
                st.setTimestamp(5, Timestamp.from(from)); st.setString(6, title.lowercase()); st.setString(7, doc.toString()); st.executeUpdate()
            }
            alerts++
        }

        fun timelineRow(id: String, incidentId: String, at: Instant, kind: String, actorKind: String, actorId: String, actorName: String, text: String) {
            val doc = buildJsonObject {
                put("id", id); put("incidentId", incidentId); put("at", at.toString()); put("kind", kind); actor(actorKind, actorId, actorName); put("text", text)
                putJsonObject("data") {}
            }
            c.prepareStatement("insert into timeline (id, incident_id, at, doc) values (?, ?, ?, ?::jsonb) on conflict (id) do nothing").use { st ->
                st.setString(1, id); st.setString(2, incidentId); st.setTimestamp(3, Timestamp.from(at)); st.setString(4, doc.toString()); st.executeUpdate()
            }
            timeline++
        }

        val history = (0 until 30).map { i ->
            val (title, slug) = titles[i % titles.size]
            Triple(title, slug, severities[rnd.nextInt(severities.size)]) to now.minus(Duration.ofHours(rnd.nextLong(8, 24 * 60)))
        }.sortedBy { it.second }
        for ((index, entry) in history.withIndex()) {
            val (t, start) = entry
            val (title, slug, severity) = t
            val id = stableId("incident:$index")
            val (service, rule) = causes.getValue(slug).let { it[rnd.nextInt(it.size)] }
            val discovered = start.plus(Duration.ofMinutes(rnd.nextLong(1, 20)))
            val reported = discovered.plus(Duration.ofMinutes(rnd.nextLong(1, 8)))
            val ack = reported.plus(Duration.ofMinutes(rnd.nextLong(1, 12)))
            val resolved = ack.plus(Duration.ofMinutes(rnd.nextLong(15, 360)))
            val alertIds = (0 until rnd.nextInt(1, 4)).map { k ->
                stableId("incident:$index:alert:$k").also { aid ->
                    alertRow(aid, slug, service, if (k == 0) rule else "${rule}Secondary", severity, start.plus(Duration.ofMinutes(k.toLong())), resolved,
                        rnd.nextLong(1, 40), id, sources[rnd.nextInt(sources.size)])
                }
            }
            val required = severity in setOf("SEV1", "SEV2")
            val published = required && rnd.nextInt(3) > 0
            val number = c.createStatement().use { st -> st.executeQuery("select nextval('incident_number')").use { rs -> rs.next(); rs.getLong(1) } }
            val key = "INC-$number"
            timelineRow(stableId("incident:$index:tl:alert"), id, start, "ALERT", "SYSTEM", "system", "Mayday", "Alert from acme-shop: $rule on $service")
            timelineRow(stableId("incident:$index:tl:declared"), id, reported, "STATUS", "SYSTEM", "system", "Mayday", "Incident declared as $severity.")
            timelineRow(stableId("incident:$index:tl:resolved"), id, resolved, "STATUS", "SYSTEM", "system", "Mayday", "Status changed from MONITORING to RESOLVED.")
            val doc = buildJsonObject {
                put("id", id); put("number", number); put("key", key); put("title", title)
                put("description", "Customers of Acme Shop saw the problem. The on-call engineer confirmed it on the dashboards.")
                put("severity", severity); put("status", "CLOSED")
                putJsonArray("teamIds") { add(kotlinx.serialization.json.JsonPrimitive(team.getValue(slug).id)) }
                admin?.let { put("commanderId", it.first) }
                put("impactStartedAt", start.toString()); put("impactEndedAt", resolved.toString()); put("discoveredAt", discovered.toString())
                put("reportedAt", reported.toString()); put("acknowledgedAt", ack.toString()); put("resolvedAt", resolved.toString())
                put("postmortemRequired", required)
                if (required) put("postmortemDueAt", resolved.plus(Duration.ofDays(7)).toString())
                if (published) putJsonObject("postmortem") {
                    put("status", "PUBLISHED"); put("summary", "$title for part of the customers."); put("impact", "Some requests to $service failed.")
                    put("rootCause", "A change reduced the capacity of $service."); put("detection", "The rule $rule fired."); put("resolution", "We rolled back the change.")
                    put("lessons", "Add a canary stage for $service.")
                    putJsonArray("actionItems") { addJsonObject { put("text", "Add a canary stage for $service"); put("owner", "Team $slug"); put("done", false) } }
                }
                put("resolutionNotes", "We rolled back the change to $service.")
                putJsonArray("alertIds") { alertIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                putJsonObject("labels") { put("app", "acme-shop"); put("service", service) }
                putJsonObject("createdBy") { put("kind", "SYSTEM"); put("id", "system"); put("name", "Mayday") }
                put("createdAt", reported.toString()); put("updatedAt", resolved.toString()); put("version", 1)
            }
            c.prepareStatement("insert into incidents (id, number, status, severity, team_ids, reported_at, search, version, doc) values (?, ?, 'CLOSED', ?, ?, ?, ?, 1, ?::jsonb) on conflict (id) do nothing").use { st ->
                st.setString(1, id); st.setLong(2, number); st.setString(3, severity); st.setArray(4, c.createArrayOf("text", arrayOf(team.getValue(slug).id)))
                st.setTimestamp(5, Timestamp.from(reported)); st.setString(6, "$key $title".lowercase()); st.setString(7, doc.toString()); st.executeUpdate()
            }
            incidents++
        }
        repeat(120) { i ->
            val slug = causes.keys.elementAt(rnd.nextInt(causes.size))
            val (service, rule) = causes.getValue(slug).let { it[rnd.nextInt(it.size)] }
            val from = now.minus(Duration.ofMinutes(rnd.nextLong(30, 60L * 24 * 60)))
            alertRow(stableId("noise:$i"), slug, service, rule, listOf("SEV3", "SEV4", "SEV4", "SEV5")[rnd.nextInt(4)], from,
                from.plus(Duration.ofMinutes(rnd.nextLong(2, 45))), rnd.nextLong(1, 6), null, sources[rnd.nextInt(sources.size)])
        }
        return Result(true, incidents, alerts, timeline)
    }

    companion object {
        /** A fixed id for a history row: the same [key] gives the same id in every run. Mayday ids are 32 hex characters. */
        fun stableId(key: String): String =
            MessageDigest.getInstance("SHA-256").digest("acme-shop/$key".toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

        fun main(env: Map<String, String> = System.getenv()): Int {
            val url = env["ACME_DATABASE_URL"]?.trim().orEmpty().ifEmpty { System.err.println("acme-shop history: set ACME_DATABASE_URL"); return 2 }
            val jdbc = if (url.startsWith("jdbc:")) url else "jdbc:$url"
            val r = History({ DriverManager.getConnection(jdbc, env["ACME_DATABASE_USER"], env["ACME_DATABASE_PASSWORD"]) }).write()
            println(if (r.written) "acme-shop history: wrote ${r.incidents} incidents, ${r.alerts} alerts, ${r.timeline} timeline entries"
                    else "acme-shop history: complete, nothing written")
            return 0
        }
    }
}

