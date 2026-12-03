package mayday.shared.domain.secondary.inmemory

import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.CopyOnWriteArrayList
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.secondary.AuditBatch
import mayday.audit.domain.secondary.AuditSink

/** Keeps every audit batch in memory. */
@TestComponent
class RecordingSink : AuditSink {
    override val name = "recording"
    val records = CopyOnWriteArrayList<AuditRecord>()
    val lines = CopyOnWriteArrayList<String>()

    override fun write(batch: AuditBatch) {
        records += batch.records
        lines += batch.lines
    }
}
