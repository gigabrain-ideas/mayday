package mayday.audit.infrastructure

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.shared.infrastructure.credentials.CredentialProvider
import mayday.shared.infrastructure.json.JSON
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SentinelSinkContractTest : HttpDestinationContract() {
    private val credential =
        object : CredentialProvider {
            var invalidated = 0

            override suspend fun token() = "entra-token"

            override fun invalidate() {
                invalidated++
            }
        }

    override fun sink() = SentinelSink(URI(base), "dcr-123", "Custom-MaydayAudit_CL", credential)

    override fun received() =
        requests.flatMap { r ->
            (JSON.parseToJsonElement(r.body) as JsonArray).map { o -> JsonObject(o.jsonObject - "TimeGenerated").toString() }
        }

    override fun broken() = sink().also { status = 503 }

    @Test
    fun `posts to the data collection rule stream with an Entra token and TimeGenerated`() {
        val b = batch(3)
        sink().write(b)
        val r = requests.single()
        assertEquals("/dataCollectionRules/dcr-123/streams/Custom-MaydayAudit_CL", r.path)
        assertEquals("api-version=2023-01-01", r.query)
        assertEquals("Bearer entra-token", r.headers["authorization"])
        val rows = JSON.parseToJsonElement(r.body).jsonArray.map { it.jsonObject }
        assertEquals(b.records.map { it.time.toString() }, rows.map { it["TimeGenerated"]!!.jsonPrimitive.content })
    }

    @Test
    fun `a refused token is fetched again on the next try`() {
        status = 401
        assertFailsWith<Exception> { sink().write(batch(1)) }
        assertEquals(1, credential.invalidated)
    }
}
