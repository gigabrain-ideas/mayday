package mayday.audit.domain.secondary

import mayday.audit.domain.model.SinkStats

/** Port that brings each batch to every [AuditSink] in the background and repeats a failed delivery. */
interface AuditDelivery {
    /** Accepts the batch and returns at once. */
    fun offer(batch: AuditBatch)

    /** Waits until every sink has every accepted batch or [timeoutMs] passed. Returns true when all were delivered. */
    fun flush(timeoutMs: Long): Boolean

    /** The counters of each sink. */
    fun stats(): List<SinkStats>
}
