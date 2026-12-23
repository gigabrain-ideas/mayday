package mayday.audit.domain.primary

import mayday.audit.infrastructure.AuditChain
import mayday.audit.infrastructure.AuditRecordLine
import mayday.audit.infrastructure.toDomain
import mayday.audit.infrastructure.toLine
import mayday.shared.infrastructure.json.JSON
import kotlin.test.Test
import kotlin.test.assertEquals

/** A stored export of an earlier release. Never change the sample: a changed byte means that old exports fail verification. */
class AuditExportContractTest {
    private val export =
        checkNotNull(javaClass.getResource("/audit/export-v1.jsonl"))
            .readText()
            .lines()
            .filter { it.isNotEmpty() }

    @Test
    fun `an auditor verifies an export that an earlier release wrote`() {
        val report = AuditChain.verify(export.asSequence(), AuditChain.key("export-sample-secret"))
        assertEquals(emptyList(), report.problems)
        assertEquals(0, report.unreadable)
        assertEquals(mapOf("mayday-7c9f/0b1e2d3c" to 1L..4L), report.instances)
    }

    @Test
    fun `Mayday writes the records of an earlier release again byte for byte`() {
        val written =
            export.map {
                JSON
                    .encodeToString(
                        AuditRecordLine.serializer(),
                        JSON.decodeFromString(AuditRecordLine.serializer(), it).toDomain().toLine(),
                    )
            }
        assertEquals(export, written)
    }
}
