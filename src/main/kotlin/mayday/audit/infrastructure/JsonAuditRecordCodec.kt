package mayday.audit.infrastructure

import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.secondary.AuditRecordCodec
import mayday.shared.infrastructure.json.JSON
import org.springframework.stereotype.Component

/** One JSON object per record: [AuditRecordLine]. */
@Component
class JsonAuditRecordCodec : AuditRecordCodec {
    override fun encode(record: AuditRecord): String = JSON.encodeToString(AuditRecordLine.serializer(), record.toLine())

    override fun decode(line: String): AuditRecord? =
        runCatching { JSON.decodeFromString(AuditRecordLine.serializer(), line.trim()).toDomain() }.getOrNull()
}
