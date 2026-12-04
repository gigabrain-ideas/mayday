package mayday.audit.infrastructure

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.audit.domain.secondary.AuditSinkContract
import mayday.shared.infrastructure.json.JSON
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class FileSinkContractTest : AuditSinkContract() {
    private val dir: Path = Files.createTempDirectory("audit")
    private val file = dir.resolve("logs/audit.jsonl")

    override fun sink() = FileSink(file)

    override fun received() = Files.readAllLines(file).filter { it.isNotBlank() }

    override fun broken() = FileSink(dir)

    @Test
    fun `appends across batches and survives rotation`() {
        val s = sink()
        s.write(batch(2))
        Files.move(file, dir.resolve("logs/audit.jsonl.1"))
        val second = batch(3)
        s.write(second)
        assertEquals(
            second.records.map { it.id },
            received().map {
                JSON
                    .parseToJsonElement(it)
                    .jsonObject["id"]!!
                    .jsonPrimitive.content
            },
        )
    }
}
