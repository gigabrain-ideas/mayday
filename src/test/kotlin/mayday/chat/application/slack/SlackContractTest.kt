package mayday.chat.application.slack

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.ServerContract
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.audit.domain.services.AuditLog
import mayday.eventually
import mayday.incidents.domain.model.IncidentFilter
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.TargetKind
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.services.Crypto
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.slack.text
import mayday.shared.infrastructure.testcontainers.Gateway
import mayday.shared.infrastructure.testcontainers.Slack
import mayday.suspendTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a person does with Mayday from Slack: the /mayday command and the buttons of a page. Requests come through the gateway, signed as Slack
 * signs them and with no access token. [Slack] plays the Web API.
 */
@TestPropertySource(
    properties = [
        "mayday.test.context=slack-contract",
        "mayday.slack.bot-token=${Slack.TOKEN}",
        "mayday.slack.signing-secret=${Slack.SIGNING_SECRET}",
    ],
)
class SlackContractTest
    @Autowired
    constructor(
        private val audited: RecordingSink,
        private val auditLog: AuditLog,
    ) : ServerContract() {
        companion object {
            const val MEMBER = "U1MEMBER"
            const val VIEWER = "U2VIEWER"

            @DynamicPropertySource
            @JvmStatic
            fun slack(registry: DynamicPropertyRegistry) {
                registry.add("mayday.slack.api-url") { Slack.apiUrl }
            }
        }

        private lateinit var gateway: Gateway

        @BeforeAll
        fun startGateway() {
            gateway = Gateway(httpPort, grpcPort.port, Path.of("src/test/resources/frontend"))
        }

        @AfterAll
        fun stopGateway() = gateway.close()

        @BeforeTest
        fun workspace() {
            Slack.reset()
            Slack.member(MEMBER, "member@example.com")
            Slack.member(VIEWER, "viewer@example.com")
        }

        private fun slackSends(
            path: String,
            vararg form: Pair<String, String>,
            secret: String = Slack.SIGNING_SECRET,
        ): HttpResponse<String> {
            val body = form.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
            val time = Instant.now().epochSecond.toString()
            val request =
                HttpRequest
                    .newBuilder(URI(gateway.url + path))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("X-Slack-Request-Timestamp", time)
                    .header("X-Slack-Signature", "v0=" + Crypto.hmacHex(secret, "v0:$time:$body"))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build()
            return http.send(request, HttpResponse.BodyHandlers.ofString())
        }

        /** The answer that only this person sees. */
        private suspend fun type(
            text: String,
            person: String = MEMBER,
        ): String {
            val id = Ids.new().toString()
            val form = arrayOf("command" to "/mayday", "text" to text, "user_id" to person, "response_url" to Slack.responseUrl(id))
            assertEquals(200, slackSends("/slack/commands", *form).statusCode())
            eventually(10_000, "no answer to: $text") { Slack.responses(id).isNotEmpty() }
            val answer = JSON.parseToJsonElement(Slack.responses(id).single()).jsonObject
            assertEquals("ephemeral", answer.text("response_type"))
            return answer.text("text")!!
        }

        /** What Mayday tells Slack after a button: the call of [method] that [match]es. */
        private suspend fun told(
            method: String,
            match: (Map<String, String>) -> Boolean = { true },
        ): Map<String, String> {
            eventually(5000, "no $method") { Slack.calls(method).any(match) }
            return Slack.calls(method).single(match)
        }

        /** The member is on call for the team, so each alert of the team pages them. */
        private suspend fun memberOnCall() =
            asCaller(principal("lead")) {
                if (escalationQueries.policies(team.id).isEmpty()) {
                    val levels = listOf(EscalationLevel(5, listOf(EscalationTarget(TargetKind.USER, userOf("member").id))))
                    escalationService.create(EscalationPolicyInput(team.id, "Checkout", levels = levels, teamDefault = true))
                }
            }

        private fun press(
            action: String,
            value: String,
            person: String = MEMBER,
        ): Int {
            val payload =
                buildJsonObject {
                    put("type", "block_actions")
                    putJsonObject("user") { put("id", person) }
                    putJsonObject("channel") { put("id", "D1") }
                    putJsonObject("message") { put("ts", "17.42") }
                    putJsonArray("actions") {
                        addJsonObject {
                            put("action_id", action)
                            put("value", value)
                        }
                    }
                }
            return slackSends("/slack/interactions", "payload" to payload.toString()).statusCode()
        }

        private suspend fun fire(title: String): Alert =
            asCaller(principal("lead")) { alertService.ingest(AlertSignal(title, Severity.SEV2, listOf("checkout"))).alert }

        private suspend fun alert(id: UUID): Alert = asCaller(principal("viewer")) { alertQueries.get(id) }

        private suspend fun incidents(title: String) =
            asCaller(principal("viewer")) { incidentQueries.list(IncidentFilter(query = title), null, 10) }.items

        private val member get() = Actor.User(userOf("member").id, "member")

        @Test
        fun `the person on call gets the page in Slack, acknowledges it with the button, and the message says who took it`() =
            suspendTest {
                memberOnCall()
                val fired = fire("Payments are slow")
                val page = Slack.calls("chat.postMessage").single { "Payments are slow" in it.getValue("text") }
                assertEquals(MEMBER, page["channel"])
                val button: JsonObject =
                    JSON
                        .parseToJsonElement(page.getValue("blocks"))
                        .jsonArray[1]
                        .jsonObject["elements"]!!
                        .jsonArray
                        .first()
                        .jsonObject

                assertEquals(200, press(button.text("action_id")!!, button.text("value")!!))

                val update = told("chat.update")
                assertEquals(AlertStatus.ACKNOWLEDGED to member, alert(fired.id).let { it.status to it.acknowledgedBy })
                assertEquals("D1" to "17.42", update["channel"] to update["ts"])
                assertContains(update.getValue("text"), "SEV2 acknowledged by member.")
                assertContains(update.getValue("blocks"), "\"resolve\"")
            }

        @Test
        fun `a person resolves an alert with the button and the message keeps no buttons`() =
            suspendTest {
                val fired = fire("Queue is long")
                assertEquals(200, press("resolve", "${fired.id}"))
                assertEquals(1, JSON.parseToJsonElement(told("chat.update").getValue("blocks")).jsonArray.size)
                assertEquals(AlertStatus.RESOLVED to member, alert(fired.id).let { it.status to it.resolvedBy })
            }

        @Test
        fun `a viewer presses Acknowledge, the alert keeps firing, and the thread says why`() =
            suspendTest {
                val fired = fire("Viewer looks")
                assertEquals(200, press("acknowledge", "${fired.id}", VIEWER))
                val reply = told("chat.postMessage") { it["thread_ts"] == "17.42" }
                assertEquals(AlertStatus.FIRING, alert(fired.id).status)
                assertEquals("D1", reply["channel"])
                assertContains(reply.getValue("text"), "permission")
            }

        @Test
        fun `Slack does not change the message, but the alert stays acknowledged`() =
            suspendTest {
                Slack.stub("chat.update", """{"ok":false,"error":"message_not_found"}""")
                val fired = fire("Message is gone")
                assertEquals(200, press("acknowledge", "${fired.id}"))
                told("chat.update")
                assertEquals(AlertStatus.ACKNOWLEDGED, alert(fired.id).status)
            }

        @Test
        fun `the page channel is slow, but Slack gets its answer in time and the person gets the result`() =
            suspendTest {
                memberOnCall()
                Slack.stub("chat.postMessage", """{"ok":true}""", delayMillis = 4000)
                val id = Ids.new().toString()
                val start = System.nanoTime()
                val form =
                    arrayOf("text" to "declare SEV2 checkout Slow pages", "user_id" to MEMBER, "response_url" to Slack.responseUrl(id))
                assertEquals(200, slackSends("/slack/commands", *form).statusCode())
                val millis = (System.nanoTime() - start) / 1_000_000
                assertTrue(millis < 3000, "Slack waits 3 seconds, Mayday took $millis ms")
                eventually(10_000, "no result") { Slack.responses(id).isNotEmpty() }
                assertContains(Slack.responses(id).single(), "SEV2 declared.")
                assertEquals(1, incidents("Slow pages").size)
            }

        @Test
        fun `Slack does not know the person who presses a button, and the thread says that nothing changed`() =
            suspendTest {
                val fired = fire("Unknown person")
                assertEquals(200, press("acknowledge", "${fired.id}", "U7UNKNOWN"))
                assertContains(told("chat.postMessage") { it["thread_ts"] == "17.42" }.getValue("text"), "Nothing changed")
                assertEquals(AlertStatus.FIRING, alert(fired.id).status)
            }

        @Test
        fun `a person acknowledges an alert that somebody else resolved, and the message names both`() =
            suspendTest {
                val fired = fire("Two people")
                asCaller(principal("member")) { alertService.acknowledge(fired.id) }
                asCaller(principal("lead")) { alertService.resolve(fired.id) }
                assertEquals(200, press("resolve", "${fired.id}"))
                assertContains(told("chat.update").getValue("text"), "SEV2 resolved by lead. Acknowledged by member.")
            }

        @Test
        fun `Mayday reads a request of 1 MiB and refuses a larger one`() {
            val frame = "payload=" + URLEncoder.encode("""{"a":""}""", Charsets.UTF_8)

            fun sized(size: Int) =
                slackSends("/slack/interactions", "payload" to """{"a":"${"x".repeat(size - frame.length)}"}""").statusCode()
            assertEquals(200, sized(1024 * 1024))
            assertEquals(413, sized(1024 * 1024 + 1))
        }

        @Test
        fun `a payload that is no Slack interaction is a bad request`() {
            assertEquals(400, slackSends("/slack/interactions", "payload" to "no json").statusCode())
            assertEquals(400, slackSends("/slack/interactions").statusCode())
        }

        @Test
        fun `Slack is slow to name the person, and the audit still says who was refused`() =
            suspendTest {
                Slack.member("U8SLOW", "viewer@example.com", delayMillis = 3000)
                auditLog.flush()
                val before = audited.records.size
                type("declare SEV2 checkout Slow refusal", "U8SLOW")
                auditLog.flush()
                val records = audited.records.drop(before).filter { it.action == "http:POST /slack/commands" }
                assertEquals(listOf("viewer@example.com" to "forbidden"), records.map { it.actor.email to it.reason })
            }

        @Test
        fun `a person declares an incident for a team and gets its link`() =
            suspendTest {
                val answer = type("declare sev2 checkout Card payments fail &lt;EU&gt;")
                val incident = incidents("Card payments fail").single()
                assertEquals("Card payments fail <EU>", incident.title)
                assertEquals(Severity.SEV2 to listOf(team.id), incident.severity to incident.teamIds)
                assertEquals(member, incident.createdBy)
                assertContains(answer, "/incidents/${incident.key}|${incident.key} Card payments fail &lt;EU&gt;>")
            }

        @Test
        fun `a person acknowledges by link and resolves by id with a note`() =
            suspendTest {
                val fired = fire("Disk is full")
                assertContains(type("ack https://mayday.example.com/alerts/${fired.id}?tab=history"), "SEV2 acknowledged by member.")
                assertContains(type("resolve ${fired.id} Cleaned the logs"), "SEV2 resolved by member.")
                assertEquals(AlertStatus.RESOLVED, alert(fired.id).status)
            }

        @Test
        fun `a command that is not complete explains itself and changes nothing`() =
            suspendTest {
                assertContains(type(""), "Commands:")
                assertContains(type("declare checkout Payments fail"), "declare SEV2 checkout")
                assertContains(type("declare SEV2 checkout"), "declare SEV2 checkout")
                assertContains(type("declare SEV2 nobody Lost title"), "No team has the alert label 'nobody'")
                assertContains(type("ack 42"), "not a valid alert id")
                assertEquals(emptyList(), incidents("Lost title"))
            }

        @Test
        fun `a viewer cannot declare an incident from Slack`() =
            suspendTest {
                assertContains(type("declare SEV2 checkout Viewer declares", VIEWER), "permission")
                assertEquals(emptyList(), incidents("Viewer declares"))
            }

        @Test
        fun `only confirmed, active members of the own workspace with a Mayday account can act`() =
            suspendTest {
                Slack.member("U3OTHER", "member@example.com", workspace = "T9OTHER")
                Slack.member("U4UNCONFIRMED", "member@example.com", confirmed = false)
                Slack.member("U5LEFT", "member@example.com", deleted = true)
                Slack.member("U6NEW", "new@example.com")
                for (id in listOf("U3OTHER", "U4UNCONFIRMED", "U5LEFT")) {
                    assertContains(type("declare SEV2 checkout Impostor", id), "only members of its own Slack workspace", message = id)
                }
                assertContains(type("declare SEV2 checkout Impostor", "U6NEW"), "Sign in to Mayday one time")
                assertContains(type("declare SEV2 checkout Impostor", "U7UNKNOWN"), "Slack did not answer")
                assertEquals(emptyList(), incidents("Impostor"))
            }

        @Test
        fun `the audit names the person behind each Slack command, also when Mayday refuses it`() =
            suspendTest {
                type("declare SEV2 checkout Audited")
                type("declare SEV2 checkout Refused", VIEWER)
                slackSends("/slack/commands", "text" to "ack 1", secret = "guess")

                suspend fun record(match: (AuditRecord) -> Boolean): AuditRecord {
                    eventually(5000, "no audit record") {
                        auditLog.flush()
                        audited.records.any { it.action == "http:POST /slack/commands" && match(it) }
                    }
                    return audited.records.last { it.action == "http:POST /slack/commands" && match(it) }
                }
                val allowed = record { it.actor.email == "member@example.com" && it.outcome == AuditOutcome.SUCCESS }
                assertEquals("slack" to "slack", allowed.source.channel to allowed.credential)
                assertEquals("forbidden", record { it.actor.email == "viewer@example.com" && it.outcome == AuditOutcome.DENIED }.reason)
                assertEquals("unauthenticated", record { it.actor.type == "anonymous" && it.outcome == AuditOutcome.DENIED }.reason)
            }

        @Test
        fun `a request that Slack did not sign is refused before anything happens`() {
            val r =
                slackSends("/slack/commands", "text" to "declare SEV2 checkout Forged", "user_id" to MEMBER, secret = "guess")
            assertEquals(401, r.statusCode())
            assertEquals(401, slackSends("/slack/interactions", "payload" to "{}", secret = "guess").statusCode())
            assertEquals(emptyList(), Slack.calls("users.info"))
        }

        @Test
        fun `the gateway opens only the two Slack addresses without a token`() {
            assertEquals(403, slackSends("/slack/other").statusCode())
            assertEquals(
                403,
                http
                    .send(HttpRequest.newBuilder(URI(gateway.url + "/slack/commands")).build(), HttpResponse.BodyHandlers.ofString())
                    .statusCode(),
            )
        }
    }
