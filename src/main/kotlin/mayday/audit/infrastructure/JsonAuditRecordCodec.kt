package mayday.audit.infrastructure

import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.secondary.AuditRecordCodec
import mayday.shared.infrastructure.json.JSON
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.core.ObjectReadContext
import tools.jackson.core.StreamReadConstraints
import tools.jackson.core.StreamReadFeature
import tools.jackson.core.json.JsonFactory

/** One JSON object per record: [AuditRecordLine]. */
@Component
class JsonAuditRecordCodec : AuditRecordCodec {
    override fun encode(record: AuditRecord): String = JSON.encodeToString(AuditRecordLine.serializer(), record.toLine())

    override fun decode(line: String): AuditRecord? =
        runCatching { JSON.decodeFromString(AuditRecordLine.serializer(), line.trim()).toDomain() }.getOrNull()

    override fun hasRepeatedKey(line: String): Boolean =
        try {
            strict.createParser(ObjectReadContext.empty(), line).use { while (it.nextToken() != null) Unit }
            false
        } catch (_: JacksonException) {
            true
        }

    private companion object {
        /** An agent chooses the argument names in the details, so a long name is not a change. */
        val strict: JsonFactory =
            JsonFactory
                .builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNameLength(Int.MAX_VALUE).build())
                .build()
    }
}
