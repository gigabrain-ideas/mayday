package mayday.audit.ports.secondary

import java.util.concurrent.CopyOnWriteArrayList

/** Keeps every audit batch in memory. */
class RecordingSink : mayday.audit.ports.secondary.AuditSink {
    override val name = "recording"
    val records = CopyOnWriteArrayList<mayday.audit.domain.model.AuditRecord>()
    val lines = CopyOnWriteArrayList<String>()

    override fun write(batch: mayday.audit.ports.secondary.AuditBatch) {
        records += batch.records
        lines += batch.lines
    }
}
