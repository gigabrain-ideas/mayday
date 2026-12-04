package mayday.audit.infrastructure

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.shared.infrastructure.json.JSON
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LokiSinkContractTest : HttpDestinationContract() {
    override fun sink() =
        LokiSink(
            URI(base),
            tenant = "acme",
            headers = mapOf("Authorization" to LokiSink.basic("u", "p")),
            labels =
                mapOf("env" to "prod"),
        )

    override fun received(): List<String> {
        val values =
            requests.flatMap { r ->
                JSON.parseToJsonElement(r.body).jsonObject["streams"]!!.jsonArray.flatMap { s ->
                    s.jsonObject["values"]!!.jsonArray.map { v ->
                        v.jsonArray[0]
                            .jsonPrimitive.content
                            .toLong() to
                            v.jsonArray[1].jsonPrimitive.content
                    }
                }
            }
        return values.map { it.second }.sortedBy {
            JSON
                .parseToJsonElement(it)
                .jsonObject["seq"]!!
                .jsonPrimitive.content
                .toLong()
        }
    }

    override fun broken() = LokiSink(URI(base)).also { status = 500 }

    @Test
    fun `pushes to the Loki API with tenant, auth and low cardinality labels`() {
        sink().write(batch(4))
        assertTrue(
            requests.all {
                it.path == "/loki/api/v1/push" && it.headers["x-scope-orgid"] == "acme" &&
                    it.headers["authorization"]!!.startsWith("Basic ")
            },
        )
        val labels =
            requests.flatMap {
                JSON.parseToJsonElement(it.body).jsonObject["streams"]!!.jsonArray.map { s ->
                    s.jsonObject["stream"] as JsonObject
                }
            }
        assertTrue(labels.all { it.keys == setOf("app", "stream", "env", "category", "outcome") })
        assertEquals(setOf("success", "denied"), labels.map { it["outcome"]!!.jsonPrimitive.content }.toSet())
    }

    @Test
    fun `timestamps are the record times in nanoseconds`() {
        val b = batch(2)
        sink().write(b)
        val stamps =
            requests
                .flatMap { r ->
                    JSON.parseToJsonElement(r.body).jsonObject["streams"]!!.jsonArray.flatMap { s ->
                        s.jsonObject["values"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.content }
                    }
                }.toSet()
        assertEquals(b.records.map { (it.time.epochSecond * 1_000_000_000L + it.time.nano).toString() }.toSet(), stamps)
    }
}
