package mayday.audit.infrastructure

import kotlinx.serialization.json.jsonArray
import mayday.shared.infrastructure.json.JSON
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HttpSinkContractTest : HttpDestinationContract() {
    override fun sink() = HttpSink(URI("$base/ingest"), mapOf("Authorization" to "Splunk abc"))

    override fun received() = requests.flatMap { r -> JSON.parseToJsonElement(r.body).jsonArray.map { it.toString() } }

    override fun broken() = HttpSink(URI("$base/ingest")).also { status = 500 }

    @Test
    fun `sends the configured headers and NDJSON on request`() {
        HttpSink(URI("$base/ingest"), mapOf("Authorization" to "Splunk abc"), ndjson = true).write(batch(3))
        val r = requests.single()
        assertEquals("Splunk abc", r.headers["authorization"])
        assertEquals("application/x-ndjson", r.headers["content-type"])
        assertEquals(5, r.body.lines().count { it.isNotBlank() }, "3 entries plus audit.started and audit.stopped")
    }

    @Test
    fun `splits large batches below the size limit`() {
        HttpSink(URI("$base/ingest"), maxBytes = 2_000).write(batch(10))
        assertTrue(requests.size > 1)
        assertTrue(requests.all { it.body.toByteArray().size <= 2_000 })
        assertEquals(12, received().size, "10 entries plus audit.started and audit.stopped")
    }
}
