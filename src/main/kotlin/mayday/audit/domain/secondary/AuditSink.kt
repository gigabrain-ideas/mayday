package mayday.audit.domain.secondary

import mayday.audit.domain.model.AuditRecord

/** Port to a destination of the stream: stdout, a file, Loki, Microsoft Sentinel, any HTTP collector. */
interface AuditSink {
    val name: String

    /** Delivers the batch or throws. The audit stream retries a failed batch. */
    fun write(batch: AuditBatch)
}

/** [lines] are the JSON lines of [records], encoded once for all sinks. */
class AuditBatch(
    val records: List<AuditRecord>,
    val lines: List<String>,
) {
    val size get() = records.size
}
