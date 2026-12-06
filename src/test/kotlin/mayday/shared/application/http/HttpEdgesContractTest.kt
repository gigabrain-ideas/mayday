package mayday.shared.application.http

import com.google.protobuf.Empty
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.AGENT_CLIENT
import mayday.ServerContract
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.api.v1.AuthServiceGrpcKt
import mayday.api.v1.SetAgentAdminRequest
import mayday.api.v1.UserServiceGrpcKt
import mayday.incidents.domain.model.NewIncident
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.application.grpc.Grpc
import mayday.shared.application.telemetry.BrowserTraces
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.suspendTest
import org.springframework.test.context.TestPropertySource
import java.net.http.HttpResponse
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Plain HTTP edges: browser sign-in, token exchange, MCP, alert intake and operations endpoints. */
@TestPropertySource(properties = ["mayday.test.context=http-edges-contract"])
class HttpEdgesContractTest : ServerContract() {
    private fun unique() = UUID.randomUUID().toString().take(8)

    private fun bearerHeader(secret: String) = mapOf("Authorization" to "Bearer $secret")

    private fun assertError(
        r: HttpResponse<String>,
        status: Int,
        code: String,
    ) {
        assertEquals(status, r.statusCode(), r.body())
        assertTrue(
            r
                .headers()
                .firstValue("Content-Type")
                .get()
                .startsWith("application/json"),
        )
        val body = json(r).jsonObject
        assertEquals(code, body["error"]!!.jsonPrimitive.content)
        assertTrue(body["message"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals(setOf("error", "message"), body.keys)
    }

    // ---- sign-in ----

    @Test
    fun `errors use one JSON shape with the matching status`() {
        assertError(send("POST", "/api/v1/alerts", """{"title":"x","team":"checkout"}"""), 401, "unauthenticated")
        assertError(
            send("POST", "/api/v1/alerts", """{"title":"x","team":"checkout"}""", bearerHeader("not-a-token")),
            401,
            "unauthenticated",
        )
        assertError(send("POST", "/api/v1/alerts", "{not json", bearerHeader(token("member"))), 400, "invalid")
        assertError(send("POST", "/api/v1/alerts", """{"title":"x","team":"nope"}""", bearerHeader(token("member"))), 404, "not_found")
        assertError(
            send("POST", "/api/v1/alerts", """{"title":"x","team":"checkout"}""", bearerHeader(scoped("member", TokenScope.READ))),
            403,
            "forbidden",
        )
        assertError(send("PUT", "/api/v1/alerts", "{}", bearerHeader(token("member"))), 405, "method_not_allowed")
        assertError(send("GET", "/api/v1/nothing", headers = bearerHeader(token("member"))), 404, "not_found")
        val get = send("GET", "/mcp", headers = bearerHeader(token("member")))
        assertError(get, 405, "method_not_allowed")
        assertEquals("POST", get.headers().firstValue("Allow").get())
    }

    @Test
    fun `a valid token that the identity provider issued for another application signs nobody in`() {
        val elsewhere = bearerHeader(Keycloak.token("member", scopes = emptyList()))
        assertError(send("POST", "/api/v1/alerts", """{"title":"x","team":"checkout"}""", elsewhere), 401, "unauthenticated")
    }

    // ---- agents acting for a person ----

    @Test
    fun `a person who signs in through an agent client acts through the agent`() =
        suspendTest {
            val creds =
                asCaller(principal("admin")) {
                    agentService.create(
                        AgentInput(
                            "Exchanger ${unique()}",
                            delivery = Delivery.PULL,
                            actions = setOf(AgentAction.ANALYZE),
                            clientId = AGENT_CLIENT,
                        ),
                    )
                }
            val who =
                AuthServiceGrpcKt
                    .AuthServiceCoroutineStub(
                        channel,
                    ).whoAmI(Empty.getDefaultInstance(), bearer(Keycloak.tokenThrough(AGENT_CLIENT, "member")))
            assertEquals(creds.agent.name, who.actor)
            assertEquals("member@example.com", who.onBehalfOf)
            assertEquals(setOf("READ", "WRITE"), who.scopes.split(' ').toSet())
        }

    @Test
    fun `token exchange keeps the admin scope only with the organization and the user setting`() =
        suspendTest {
            asCaller(principal("admin")) {
                agentService.create(
                    AgentInput(
                        "Admin exchanger ${unique()}",
                        delivery = Delivery.PULL,
                        actions = setOf(AgentAction.ANALYZE),
                        clientId = AGENT_CLIENT,
                    ),
                )
            }
            val adminToken = token("admin")

            fun exchange(): String = Keycloak.tokenThrough(AGENT_CLIENT, "admin")
            val authStub = AuthServiceGrpcKt.AuthServiceCoroutineStub(channel)
            val userStub = UserServiceGrpcKt.UserServiceCoroutineStub(channel)
            val optIn = SetAgentAdminRequest.newBuilder().setAllow(true).build()
            try {
                assertFalse("ADMIN" in authStub.whoAmI(Empty.getDefaultInstance(), bearer(exchange())).scopes)
                assertStatus(io.grpc.Status.Code.PERMISSION_DENIED, "forbidden") { userStub.setAgentAdmin(optIn, bearer(adminToken)) }

                asCaller(principal("admin")) { policyService.set(Scope.ORG, null, Keys.AGENT_EXCHANGE_ADMIN, "true", Enforcement.NONE) }
                assertTrue(authStub.getMe(Empty.getDefaultInstance(), bearer(adminToken)).agentAdminOrgAllowed)
                val delegated = exchange()
                assertStatus(io.grpc.Status.Code.PERMISSION_DENIED, "forbidden") { userStub.setAgentAdmin(optIn, bearer(delegated)) }
                assertTrue(userStub.setAgentAdmin(optIn, bearer(adminToken)).allowAgentAdmin)
                assertTrue("ADMIN" in authStub.whoAmI(Empty.getDefaultInstance(), bearer(exchange())).scopes)
            } finally {
                userStub.setAgentAdmin(SetAgentAdminRequest.newBuilder().setAllow(false).build(), bearer(adminToken))
                asCaller(principal("admin")) { policyService.set(Scope.ORG, null, Keys.AGENT_EXCHANGE_ADMIN, "false", Enforcement.NONE) }
            }
        }

    // ---- MCP ----

    private fun mcp(
        body: String,
        headers: Map<String, String>,
    ) = send("POST", "/mcp", body, headers)

    private fun rpc(
        id: Int,
        method: String,
        params: String = "{}",
    ) = """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""

    private fun toolNames(headers: Map<String, String>) =
        json(mcp(rpc(1, "tools/list"), headers))
            .jsonObject["result"]!!
            .jsonObject["tools"]!!
            .jsonArray
            .map {
                it.jsonObject["name"]!!.jsonPrimitive.content
            }.toSet()

    @Test
    fun `an MCP tool call with a malformed id is an error that names the argument`() =
        suspendTest {
            val call = """{"name":"get_alert","arguments":{"id":"disk-full"}}"""
            val result = json(mcp(rpc(1, "tools/call", call), bearerHeader(token("viewer")))).jsonObject["result"]!!.jsonObject
            assertEquals("true", result["isError"]!!.jsonPrimitive.content, result.toString())
            assertTrue("'id'" in result.toString(), result.toString())
        }

    @Test
    fun `MCP initialize, list and call follow JSON-RPC and RBAC`() =
        suspendTest {
            val member = bearerHeader(scoped("member", TokenScope.READ, TokenScope.WRITE))
            val init =
                json(
                    mcp(
                        rpc(
                            1,
                            "initialize",
                            """{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}""",
                        ),
                        member,
                    ),
                ).jsonObject
            assertEquals("2025-06-18", init["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
            assertEquals(
                "mayday",
                init["result"]!!
                    .jsonObject["serverInfo"]!!
                    .jsonObject["name"]!!
                    .jsonPrimitive.content,
            )
            assertEquals(202, mcp("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", member).statusCode())

            val memberTools = toolNames(member)
            assertTrue(
                "get_incident" in memberTools && "add_timeline_entry" in memberTools && "set_setting" !in memberTools,
                memberTools.toString(),
            )
            val viewerTools = toolNames(bearerHeader(token("viewer")))
            assertTrue("get_incident" in viewerTools && "add_timeline_entry" !in viewerTools, viewerTools.toString())
            assertTrue("set_setting" in toolNames(bearerHeader(token("admin"))))

            val i =
                asCaller(principal("member")) {
                    incidentService.declare(NewIncident("MCP ${unique()}", severity = Severity.SEV4, teamIds = listOf(team.id)))
                }
            val call = rpc(3, "tools/call", """{"name":"add_timeline_entry","arguments":{"ref":"${i.key}","text":"via mcp"}}""")
            val denied = json(mcp(call, member)).jsonObject["result"]!!.jsonObject
            assertEquals("true", denied["isError"]!!.jsonPrimitive.content, "write access is off by default")
            asCaller(principal("admin")) { policyService.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
            try {
                val ok = json(mcp(call, member)).jsonObject["result"]!!.jsonObject
                assertEquals("false", ok["isError"]!!.jsonPrimitive.content, ok.toString())
                assertTrue(asCaller(principal("viewer")) { incidentQueries.timeline(i.id) }.any { it.text == "via mcp" })
                val viewerCall = json(mcp(call, bearerHeader(token("viewer")))).jsonObject
                assertEquals(-32602, viewerCall["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
            } finally {
                asCaller(principal("admin")) { policyService.clear(Scope.ORG, null, Keys.MCP_WRITE) }
            }

            val read =
                json(
                    mcp(rpc(4, "tools/call", """{"name":"get_incident","arguments":{"ref":"${i.key}"}}"""), bearerHeader(token("viewer"))),
                ).jsonObject["result"]!!.jsonObject
            assertEquals("false", read["isError"]!!.jsonPrimitive.content)
            assertTrue(
                read["content"]!!
                    .jsonArray
                    .single()
                    .jsonObject["text"]!!
                    .jsonPrimitive.content
                    .contains(i.key),
            )
            assertEquals(
                -32601,
                json(mcp(rpc(5, "nope"), member))
                    .jsonObject["error"]!!
                    .jsonObject["code"]!!
                    .jsonPrimitive.int,
            )
            val batch = json(mcp("""[{"jsonrpc":"2.0","id":6,"method":"ping"},{"jsonrpc":"2.0","id":7,"method":"ping"}]""", member))
            assertEquals(2, (batch as JsonArray).size)
            assertError(mcp("{oops", member), 400, "invalid")
            assertError(mcp(rpc(8, "ping"), emptyMap()), 401, "unauthenticated")
        }

    @Test
    fun `MCP runbook tools let agents draft, only a person who owns the team approves, and a resolve without a run waits for a person`() =
        suspendTest {
            val agent =
                asCaller(principal("admin")) {
                    agentService.create(
                        AgentInput(
                            "Runbook writer ${unique()}",
                            role = OrgRole.MEMBER,
                            delivery = Delivery.PULL,
                            clientId = AGENT_CLIENT,
                        ),
                    )
                }
            val agentH = bearerHeader(agentToken())

            fun call(
                id: Int,
                tool: String,
                args: String,
                h: Map<String, String>,
            ) = json(mcp(rpc(id, "tools/call", """{"name":"$tool","arguments":$args}"""), h)).jsonObject["result"]!!.jsonObject

            fun text(r: JsonObject) =
                r["content"]!!
                    .jsonArray
                    .single()
                    .jsonObject["text"]!!
                    .jsonPrimitive.content
            assertTrue(setOf("list_runbooks", "get_runbook").all { it in toolNames(bearerHeader(token("viewer"))) })
            assertTrue("draft_runbook" !in toolNames(bearerHeader(token("viewer"))))
            asCaller(principal("admin")) { policyService.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
            try {
                val source = "prom-${unique()}"
                val drafted =
                    call(
                        1,
                        "draft_runbook",
                        """{"team":"${team.id}","title":"Disk full","body":"1. Delete old logs.","source":"$source","labels":{"service":"db"},"allowed_tools":["resolve_alert"]}""",
                        agentH,
                    )
                assertEquals("false", drafted["isError"]!!.jsonPrimitive.content, drafted.toString())
                val rb = JSON.parseToJsonElement(text(drafted)).jsonObject
                assertEquals("DRAFT", rb["status"]!!.jsonPrimitive.content)
                assertEquals(
                    "db",
                    rb["match"]!!
                        .jsonObject["labels"]!!
                        .jsonObject["service"]!!
                        .jsonPrimitive.content,
                )
                val rbId = rb["id"]!!.jsonPrimitive.content
                val byAgent = call(2, "approve_runbook", """{"id":"$rbId","version":1}""", agentH)
                assertEquals("true", byAgent["isError"]!!.jsonPrimitive.content)
                assertTrue(text(byAgent).startsWith("forbidden"), text(byAgent))
                val byLead = call(3, "approve_runbook", """{"id":"$rbId","version":1}""", bearerHeader(token("lead")))
                assertEquals(
                    "APPROVED",
                    JSON
                        .parseToJsonElement(text(byLead))
                        .jsonObject["status"]!!
                        .jsonPrimitive.content,
                    text(byLead),
                )
                val listed = call(4, "list_runbooks", """{"team":"${team.id}"}""", bearerHeader(token("viewer")))
                assertTrue(rbId in text(listed))

                val alert =
                    asCaller(principal("member")) {
                        alertService.ingest(
                            AlertSignal(
                                "Disk ${unique()}",
                                Severity.SEV4,
                                listOf("checkout"),
                                source = source,
                                labels = mapOf("service" to "db"),
                            ),
                        )
                    }.alert
                val resolved = JSON.parseToJsonElement(text(call(5, "resolve_alert", """{"id":"${alert.id}"}""", agentH))).jsonObject
                assertEquals("RESOLVED", resolved["status"]!!.jsonPrimitive.content)
                assertEquals(agent.agent.id.toString(), resolved["resolvedBy"]!!.jsonObject["id"]!!.jsonPrimitive.content)
                assertNull(resolved["resolvedUnderRunbook"], "an agent with no run on the alert does not follow the runbook")
            } finally {
                asCaller(principal("admin")) { policyService.clear(Scope.ORG, null, Keys.MCP_WRITE) }
            }
        }

    // ---- alert intake ----

    @Test
    fun `alert intake answers 201 for new alerts and 200 for duplicates`() {
        val h = bearerHeader(scoped("member", TokenScope.ALERTS_INGEST))
        val body = """{"title":"Queue lag","severity":"SEV4","team":"checkout","fingerprint":"lag-${unique()}","labels":{"q":"orders"}}"""
        val first = send("POST", "/api/v1/alerts", body, h)
        assertEquals(201, first.statusCode(), first.body())
        val created = json(first).jsonObject
        assertEquals(true.toString(), created["created"]!!.jsonPrimitive.content)
        assertEquals("api", created["alert"]!!.jsonObject["source"]!!.jsonPrimitive.content)
        val second = send("POST", "/api/v1/alerts", body, h)
        assertEquals(200, second.statusCode())
        assertEquals(
            2,
            json(second)
                .jsonObject["alert"]!!
                .jsonObject["count"]!!
                .jsonPrimitive.int,
        )
        assertError(send("POST", "/api/v1/alerts", """{"severity":"SEV4"}""", h), 400, "invalid")
        assertError(send("POST", "/api/v1/alerts", "", h), 400, "invalid")
    }

    @Test
    fun `an alertmanager batch above 1000 alerts is refused whole`() {
        val h = bearerHeader(scoped("admin", TokenScope.ALERTS_INGEST))
        val one = """{"status":"firing","labels":{"alertname":"Flood","severity":"warning"}}"""
        val r = send("POST", "/api/v1/integrations/alertmanager?team=sre", """{"alerts":[${List(1001) { one }.joinToString(",")}]}""", h)
        assertEquals(413, r.statusCode(), r.body())
    }

    @Test
    fun `alertmanager webhooks map labels, severity and status`() =
        suspendTest {
            val h = bearerHeader(scoped("admin", TokenScope.ALERTS_INGEST))
            val fp = "am-${unique()}"
            val firing = """{"alerts":[{"status":"firing","fingerprint":"$fp","generatorURL":"http://prom/graph","labels":{"alertname":"HighErrors","severity":"critical","team":"checkout"},"annotations":{"summary":"5xx above 5%","description":"Checkout errors"}},
            {"status":"firing","fingerprint":"$fp-2","labels":{"alertname":"Slow","severity":"warning"}}]}"""
            val r = send("POST", "/api/v1/integrations/alertmanager?team=sre", firing, h)
            assertEquals(200, r.statusCode(), r.body())
            assertEquals(
                mapOf("created" to 2, "updated" to 0, "rejected" to 0),
                json(r)
                    .jsonObject
                    .filterKeys {
                        it != "errors"
                    }.mapValues { it.value.jsonPrimitive.int },
            )
            val alerts = asCaller(principal("viewer")) { alertQueries.list(AlertFilter(), null, 200) }.items
            val high = alerts.single { it.fingerprint == fp }
            assertEquals(Severity.SEV1, high.severity)
            assertEquals("5xx above 5%", high.title)
            assertEquals("Checkout errors", high.description)
            assertEquals("alertmanager", high.source)
            assertEquals("http://prom/graph", high.externalUrl)
            assertEquals(listOf(other.id), high.teamIds, "?team= wins over the team label")
            val slow = alerts.single { it.fingerprint == "$fp-2" }
            assertEquals(Severity.SEV3, slow.severity)
            assertEquals("Slow", slow.title)

            val resolved =
                send(
                    "POST",
                    "/api/v1/integrations/alertmanager?team=sre",
                    firing.replace("\"firing\"", "\"resolved\"").substringBefore(",\n") + "]}",
                    h,
                )
            assertEquals(
                mapOf("created" to 0, "updated" to 1, "rejected" to 0),
                json(resolved)
                    .jsonObject
                    .filterKeys {
                        it != "errors"
                    }.mapValues { it.value.jsonPrimitive.int },
            )
            assertEquals(AlertStatus.RESOLVED, asCaller(principal("viewer")) { alertQueries.get(high.id) }.status)

            assertError(
                send("POST", "/api/v1/integrations/alertmanager", """{"alerts":[{"labels":{"alertname":"NoTeam"}}]}""", h),
                400,
                "invalid",
            )
            assertError(send("POST", "/api/v1/integrations/alertmanager", "[]", h), 400, "invalid")
        }

    @Test
    fun `grafana and loki webhooks bring the panel link, the runbook link and the resolve`() =
        suspendTest {
            val h = bearerHeader(scoped("admin", TokenScope.ALERTS_INGEST))
            val name = "G${unique()}"
            val grafana = """{"receiver":"mayday","status":"firing","orgId":1,"alerts":[{"status":"firing","labels":{"alertname":"$name","severity":"critical","team":"checkout"},
            "annotations":{"summary":"Errors","runbook_url":"https://wiki.example.com/runbooks/errors"},"fingerprint":"g-$name","dashboardURL":"http://grafana/d/1",
            "panelURL":"http://grafana/d/1?viewPanel=2","values":{"A":5.2},"valueString":"[ var='A' value=5.2 ]"}]}"""
            assertEquals(200, send("POST", "/api/v1/integrations/grafana", grafana, h).statusCode())
            val list = suspend { asCaller(principal("viewer")) { alertQueries.list(AlertFilter(), null, 200) }.items }
            val g = list().single { it.fingerprint == "g-$name" }
            assertEquals("grafana", g.source)
            assertEquals(Severity.SEV1, g.severity)
            assertEquals("http://grafana/d/1?viewPanel=2", g.externalUrl)
            assertEquals("https://wiki.example.com/runbooks/errors", g.runbookUrl)
            assertEquals("[ var='A' value=5.2 ]", g.description)

            val loki = """[{"labels":{"alertname":"L$name","team":"sre"},"annotations":{"summary":"Log errors","runbook_url":"javascript:alert(1)"},
            "startsAt":"2000-01-01T00:00:00Z","generatorURL":"http://loki"}]"""
            assertEquals(200, send("POST", "/api/v1/integrations/loki/api/v2/alerts", loki, h).statusCode())
            val l = list().single { it.labels["alertname"] == "L$name" }
            assertEquals("loki", l.source)
            assertEquals(listOf(other.id), l.teamIds)
            assertEquals(AlertStatus.FIRING, l.status)
            assertNull(l.runbookUrl, "only web links are kept")
            val ended = loki.replace("\"startsAt\"", "\"endsAt\":\"2000-01-01T00:05:00Z\",\"startsAt\"")
            assertEquals(200, send("POST", "/api/v1/integrations/loki/api/v2/alerts", ended, h).statusCode())
            assertEquals(AlertStatus.RESOLVED, asCaller(principal("viewer")) { alertQueries.get(l.id) }.status)
            assertError(send("POST", "/api/v1/integrations/loki/api/v2/alerts", "{}", h), 400, "invalid")
        }

    @Test
    fun `an alertmanager batch keeps the valid alerts when one alert is invalid`() =
        suspendTest {
            val h = bearerHeader(scoped("admin", TokenScope.ALERTS_INGEST))
            val fp = "am-${unique()}"
            val body = """{"alerts":[{"status":"firing","fingerprint":"$fp-a","labels":{"alertname":"NoTeam"}},
            {"status":"firing","fingerprint":"$fp-b","labels":{"alertname":"Good","team":"checkout"}},
            {"status":"firing","fingerprint":"$fp-c","labels":{"alertname":"UnknownTeam","team":"nope"}}]}"""
            val r = send("POST", "/api/v1/integrations/alertmanager", body, h)
            assertEquals(200, r.statusCode(), r.body())
            val res = json(r).jsonObject
            assertEquals(1, res["created"]!!.jsonPrimitive.int)
            assertEquals(2, res["rejected"]!!.jsonPrimitive.int)
            assertEquals(listOf(0, 2), res["errors"]!!.jsonArray.map { it.jsonObject["index"]!!.jsonPrimitive.int })
            assertEquals(listOf("invalid", "not_found"), res["errors"]!!.jsonArray.map { it.jsonObject["error"]!!.jsonPrimitive.content })
            assertEquals(
                1,
                asCaller(principal("viewer")) { alertQueries.list(AlertFilter(), null, 200) }.items.count { it.fingerprint.startsWith(fp) },
            )
        }

    @Test
    fun `one source fingerprint sent for two teams makes one alert for each team`() =
        suspendTest {
            val h = bearerHeader(scoped("admin", TokenScope.ALERTS_INGEST))
            val fp = "am-${unique()}"
            val body = """{"alerts":[{"status":"firing","fingerprint":"$fp","labels":{"alertname":"Shared","severity":"critical"}}]}"""
            assertEquals(200, send("POST", "/api/v1/integrations/alertmanager?team=checkout", body, h).statusCode())
            val r = send("POST", "/api/v1/integrations/alertmanager?team=sre", body, h)
            assertEquals(
                mapOf("created" to 1, "updated" to 0),
                json(r)
                    .jsonObject
                    .filterKeys {
                        it in setOf("created", "updated")
                    }.mapValues { it.value.jsonPrimitive.int },
            )
            val alerts = asCaller(principal("viewer")) { alertQueries.list(AlertFilter(), null, 200) }.items.filter { it.fingerprint == fp }
            assertEquals(setOf(team.id, other.id), alerts.flatMap { it.teamIds }.toSet())
        }

    @Test
    fun `an ingest token for one team cannot resolve the alert of another team by its fingerprint`() =
        suspendTest {
            val fp = "fp-${unique()}"
            val sre =
                send("POST", "/api/v1/alerts", """{"title":"Disk full","team":"sre","fingerprint":"$fp"}""", bearerHeader(token("admin")))
            assertEquals(201, sre.statusCode(), sre.body())
            val id =
                json(sre)
                    .jsonObject["alert"]!!
                    .jsonObject["id"]!!
                    .jsonPrimitive.content
            val ingest = bearerHeader(scoped("member", TokenScope.ALERTS_INGEST))
            send("POST", "/api/v1/alerts", """{"title":"Disk full","team":"checkout","fingerprint":"$fp","status":"RESOLVED"}""", ingest)
            assertEquals(AlertStatus.FIRING, asCaller(principal("viewer")) { alertQueries.get(Ids.of(id)) }.status)
        }

    // ---- operations ----

    @Test
    fun `browser tracing is off by default`() {
        val headers = bearerHeader(token("member"))
        assertError(send("POST", BrowserTraces.PATH, """{"resourceSpans":[]}""", headers), 404, "not_found")
    }

    @Test
    fun `Mayday serves only APIs - unknown paths answer 404 and API answers carry the API headers`() {
        assertEquals(404, send("GET", "/incidents/INC-1").statusCode())
        assertEquals(401, send("GET", "/api/v1/nothing").statusCode())
        val api = send("GET", "/api/v1/nothing", headers = bearerHeader(token("member")))
        assertEquals(404, api.statusCode())
        assertNull(api.headers().firstValue("Content-Security-Policy").orElse(null))
        assertEquals("nosniff", api.headers().firstValue("X-Content-Type-Options").get())
    }

    @Test
    fun `probes respond on the HTTP port, health and metrics only on the management port`() {
        assertEquals(200, send("GET", "/livez").statusCode())
        assertEquals(200, send("GET", "/readyz").statusCode())
        assertTrue(send("GET", "/metrics").body().lines().none { it.startsWith("jvm_") }, "metrics on the public port")
        val management = "http://127.0.0.1:$managementPort"
        val health =
            http.send(
                java.net.http.HttpRequest
                    .newBuilder(java.net.URI.create("$management/healthz"))
                    .build(),
                java.net.http.HttpResponse.BodyHandlers
                    .ofString(),
            )
        assertEquals(200, health.statusCode())
        assertEquals("UP", json(health).jsonObject["status"]!!.jsonPrimitive.content)
        val metrics =
            http.send(
                java.net.http.HttpRequest
                    .newBuilder(java.net.URI.create("$management/metrics"))
                    .build(),
                java.net.http.HttpResponse.BodyHandlers
                    .ofString(),
            )
        assertEquals(200, metrics.statusCode())
        assertTrue(metrics.body().contains("mayday_live_connections"), metrics.body().take(300))
        assertNotNull(metrics.body().lines().firstOrNull { it.startsWith("jvm_") })
    }
}
