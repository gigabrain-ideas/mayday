package mayday.chat.application.msteams

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mayday.ServerContract
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.audit.domain.services.AuditLog
import mayday.eventually
import mayday.incidents.domain.model.IncidentFilter
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.TargetKind
import mayday.organization.domain.primary.asCaller
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.text
import mayday.shared.infrastructure.testcontainers.Gateway
import mayday.shared.infrastructure.testcontainers.MsTeams
import mayday.shared.infrastructure.testcontainers.WireMock
import mayday.shared.infrastructure.testcontainers.cardButtons
import mayday.shared.infrastructure.testcontainers.cardLines
import mayday.suspendTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * What a person does with Mayday from Microsoft Teams: messages to the bot, and the buttons of a page. Requests come through the gateway with
 * a token that Microsoft signed. [MsTeams] plays the servers of Microsoft.
 */
@TestPropertySource(
    properties = [
        "mayday.test.context=msteams-contract",
        "mayday.msteams.app-id=${MsTeams.APP_ID}",
        "mayday.msteams.client-secret=${MsTeams.CLIENT_SECRET}",
        "mayday.msteams.tenant-id=${MsTeams.TENANT_ID}",
    ],
)
class MsTeamsContractTest
    @Autowired
    constructor(
        private val audited: RecordingSink,
        private val auditLog: AuditLog,
    ) : ServerContract() {
        companion object {
            val MEMBER: UUID = UUID.randomUUID()
            val VIEWER: UUID = UUID.randomUUID()

            @DynamicPropertySource
            @JvmStatic
            fun microsoft(registry: DynamicPropertyRegistry) {
                val teams = MsTeams.properties()
                registry.add("mayday.msteams.service-url") { teams.serviceUrl }
                registry.add("mayday.msteams.graph-url") { teams.graphUrl }
                registry.add("mayday.msteams.login-url") { teams.loginUrl }
                registry.add("mayday.msteams.keys-url") { teams.keysUrl }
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
        fun organization() {
            MsTeams.reset()
            MsTeams.member(MEMBER, "member@example.com")
            MsTeams.member(VIEWER, "viewer@example.com")
        }

        private fun activity(
            type: String,
            person: UUID? = MEMBER,
            channel: String = "msteams",
            more: JsonObjectBuilder.() -> Unit = {},
        ): String =
            buildJsonObject {
                put("type", type)
                put("channelId", channel)
                put("serviceUrl", MsTeams.serviceUrl)
                putJsonObject("from") {
                    put("id", "29:$person")
                    person?.let { put("aadObjectId", "$it") }
                }
                putJsonObject("conversation") {
                    put("conversationType", "personal")
                    put("id", MsTeams.chat(person ?: MEMBER))
                }
                more()
            }.toString()

        private fun teamsSends(
            body: String,
            token: String? = MsTeams.requestToken(),
            path: String = "/msteams/messages",
        ): HttpResponse<String> {
            val request = HttpRequest.newBuilder(URI(gateway.url + path)).header("Content-Type", "application/json")
            token?.let { request.header("Authorization", "Bearer $it") }
            return http.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
        }

        /** The next message that Mayday writes in the chat with [person] while [act] runs. */
        private suspend fun answerTo(
            person: UUID,
            act: () -> Unit,
        ): JsonObject {
            val before = MsTeams.messages(person).size
            act()
            eventually(10_000, "no answer in the chat") { MsTeams.messages(person).size > before }
            return MsTeams.messages(person)[before].second
        }

        private suspend fun type(
            text: String,
            person: UUID = MEMBER,
        ): JsonObject = answerTo(person) { assertEquals(200, teamsSends(activity("message", person) { put("text", text) }).statusCode()) }

        private fun press(
            action: String,
            value: String,
            person: UUID = MEMBER,
        ) {
            val body =
                activity("invoke", person) {
                    put("name", "adaptiveCard/action")
                    put("replyToId", "17:42")
                    putJsonObject("value") {
                        putJsonObject("action") {
                            put("type", "Action.Execute")
                            put("verb", action)
                            putJsonObject("data") { put("value", value) }
                        }
                    }
                }
            val r = teamsSends(body)
            assertEquals(200, r.statusCode())
            val shown = """{"statusCode":200,"type":"application/vnd.microsoft.activity.message","value":"Mayday is on it."}"""
            assertEquals(JSON.parseToJsonElement(shown), JSON.parseToJsonElement(r.body()))
        }

        /** The message that Mayday changed after a button. */
        private suspend fun changed(): JsonObject {
            eventually(10_000, "no change of the message") { MsTeams.messages(MEMBER, "PUT").isNotEmpty() }
            val (messageId, message) = MsTeams.messages(MEMBER, "PUT").single()
            assertEquals("17:42", messageId)
            return message
        }

        /** The member is on call for the team, so each alert of the team pages them. */
        private suspend fun memberOnCall() =
            asCaller(principal("lead")) {
                val levels = listOf(EscalationLevel(5, listOf(EscalationTarget(TargetKind.USER, userOf("member").id))))
                escalationService.create(EscalationPolicyInput(team.id, "Checkout", levels = levels, teamDefault = true))
            }

        private suspend fun fire(title: String): Alert =
            asCaller(principal("lead")) { alertService.ingest(AlertSignal(title, Severity.SEV2, listOf("checkout"))).alert }

        private suspend fun alert(id: UUID): Alert = asCaller(principal("viewer")) { alertQueries.get(id) }

        private suspend fun incidents(title: String) =
            asCaller(principal("viewer")) { incidentQueries.list(IncidentFilter(query = title), null, 10) }.items

        private val member get() = Actor.User(userOf("member").id, "member")

        @Test
        fun `the person on call gets the page in Teams, acknowledges it with the button, and the message says who took it`() =
            suspendTest {
                memberOnCall()
                val fired = fire("Payments are slow")
                val page = MsTeams.messages(MEMBER).single().second
                assertContains(page.cardLines().first(), "Payments are slow")
                val (verb, value) = page.cardButtons().first().split(' ')

                press(verb, value)

                val message = changed()
                assertEquals(listOf("SEV2 acknowledged by member.", "Payments are slow"), message.cardLines())
                assertEquals("resolve ${fired.id}", message.cardButtons().first())
                assertEquals(AlertStatus.ACKNOWLEDGED to member, alert(fired.id).let { it.status to it.acknowledgedBy })
            }

        @Test
        fun `a person resolves an alert with the button and only the link stays in the message`() =
            suspendTest {
                val fired = fire("Queue is long")
                press("resolve", "${fired.id}")
                val button = changed().cardButtons().single()
                assertContains(button, "/alerts/${fired.id}")
                assertEquals(AlertStatus.RESOLVED to member, alert(fired.id).let { it.status to it.resolvedBy })
            }

        @Test
        fun `a viewer presses Acknowledge, the alert keeps firing, and a message says why`() =
            suspendTest {
                val fired = fire("Viewer looks")
                val answer = answerTo(VIEWER) { press("acknowledge", "${fired.id}", VIEWER) }
                assertContains(answer.cardLines().single(), "permission")
                assertEquals(AlertStatus.FIRING, alert(fired.id).status)
            }

        @Test
        fun `a person declares an incident for a team and gets its link`() =
            suspendTest {
                val answer = type("declare sev2 checkout Card payments fail &lt;EU&gt;")
                val incident = incidents("Card payments fail").single()
                assertEquals("Card payments fail <EU>", incident.title)
                assertEquals(Severity.SEV2 to listOf(team.id), incident.severity to incident.teamIds)
                assertEquals(member, incident.createdBy)
                assertEquals(listOf("SEV2 declared.", "${incident.key} Card payments fail <EU>"), answer.cardLines())
                assertContains(answer.cardButtons().single(), "/incidents/${incident.key}")
            }

        @Test
        fun `a person acknowledges by link and resolves by id with a note`() =
            suspendTest {
                val fired = fire("Disk is full")
                assertContains(type("ack\u00a0https://mayday.example.com/alerts/${fired.id}").cardLines(), "SEV2 acknowledged by member.")
                assertContains(type("resolve ${fired.id} Cleaned the logs").cardLines(), "SEV2 resolved by member.")
                assertEquals(AlertStatus.RESOLVED, alert(fired.id).status)
            }

        @Test
        fun `any other message brings the list of the commands`() =
            suspendTest {
                val lines = type("hello").cardLines()
                assertEquals("Commands:", lines.first())
                assertEquals(4, lines.size)
            }

        @Test
        fun `only active members of the own organization with a Mayday account can act`() =
            suspendTest {
                val guest = UUID.randomUUID().also { MsTeams.member(it, "member@example.com", type = "Guest") }
                val left = UUID.randomUUID().also { MsTeams.member(it, "member@example.com", enabled = false) }
                val stranger = UUID.randomUUID()
                for (id in listOf(guest, left, stranger)) {
                    val answer = type("declare SEV2 checkout Impostor", id).cardLines().single()
                    assertEquals("Mayday accepts only members of its own Microsoft Entra organization.", answer)
                }
                val new = UUID.randomUUID().also { MsTeams.member(it, "new@example.com") }
                assertContains(type("declare SEV2 checkout Impostor", new).cardLines().single(), "Sign in to Mayday one time")
                val unnamed = answerTo(MEMBER) { teamsSends(activity("message", null) { put("text", "declare SEV2 checkout Impostor") }) }
                assertContains(unnamed.cardLines().single(), "only members")
                assertEquals(emptyList(), incidents("Impostor"))
            }

        @Test
        fun `Microsoft does not say who the person is, and the person reads that nothing changed`() =
            suspendTest {
                MsTeams.stub("GET", "/graph/users/.*", "", status = 503, priority = 2)
                assertContains(type("declare SEV2 checkout Nobody knows").cardLines().single(), "Microsoft Teams did not answer Mayday")
                assertEquals(emptyList(), incidents("Nobody knows"))
            }

        @Test
        fun `the audit names the person behind each message, also when Mayday refuses it`() =
            suspendTest {
                val before = audited.records.size
                type("declare SEV2 checkout Audited")
                type("declare SEV2 checkout Refused", VIEWER)
                teamsSends(activity("message"), token = null)
                auditLog.flush()
                val records = audited.records.drop(before).filter { it.action == "http:POST /msteams/messages" }
                assertEquals(listOf("msteams"), records.map { it.source.channel }.distinct())
                assertEquals(
                    setOf(
                        Triple("member@example.com", AuditOutcome.SUCCESS, null),
                        Triple("viewer@example.com", AuditOutcome.DENIED, "forbidden"),
                        Triple(null, AuditOutcome.DENIED, "unauthenticated"),
                    ),
                    records.map { Triple(it.actor.email?.ifEmpty { null }, it.outcome, it.reason) }.toSet(),
                )
            }

        @Test
        fun `a request that Microsoft did not sign for this bot in Teams is refused before anything happens`() {
            val message = activity("message") { put("text", "declare SEV2 checkout Forged") }
            val forged =
                mapOf(
                    "no token" to null,
                    "a person's Mayday token" to token("member"),
                    "a key of the web chat" to MsTeams.requestToken(signedBy = MsTeams.webChatKey),
                    "another bot" to MsTeams.requestToken(audience = UUID.randomUUID().toString()),
                    "another issuer" to MsTeams.requestToken(issuer = "https://sts.windows.net/${MsTeams.TENANT_ID}/"),
                    "a token for another address" to MsTeams.requestToken(serviceUrl = "https://evil.example/teams"),
                    "a token that expired 6 minutes ago" to MsTeams.requestToken(expires = Instant.now().minusSeconds(360)),
                )
            for ((case, token) in forged) assertEquals(401, teamsSends(message, token).statusCode(), case)
            assertEquals(401, teamsSends(activity("message", channel = "webchat")).statusCode(), "another chat product")
            assertEquals(emptyList(), WireMock.requests("/graph/"))
        }

        @Test
        fun `the clocks differ by 4 minutes and the request still counts`() =
            assertEquals(200, teamsSends(activity("typing"), MsTeams.requestToken(expires = Instant.now().minusSeconds(240))).statusCode())

        @Test
        fun `Microsoft writes the name of the address claim as in its documentation and the request still counts`() =
            assertEquals(200, teamsSends(activity("typing"), MsTeams.requestToken(serviceUrlClaim = "serviceUrl")).statusCode())

        @Test
        fun `Teams tells that a person installed the app and Mayday writes nothing`() {
            assertEquals(200, teamsSends(activity("installationUpdate")).statusCode())
            assertEquals(200, teamsSends(activity("invoke") { put("name", "other") }).statusCode())
            assertEquals(emptyList(), WireMock.requests("/teams/"))
        }

        @Test
        fun `a body that is no Teams activity is a bad request`() = assertEquals(400, teamsSends("no json").statusCode())

        @Test
        fun `the gateway opens only the one Teams address without a Mayday token`() {
            assertEquals(403, teamsSends("{}", token = null, path = "/msteams/other").statusCode())
            val get = HttpRequest.newBuilder(URI(gateway.url + "/msteams/messages")).build()
            assertEquals(403, http.send(get, HttpResponse.BodyHandlers.ofString()).statusCode())
        }
    }
