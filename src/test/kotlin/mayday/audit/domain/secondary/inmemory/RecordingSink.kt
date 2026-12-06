package mayday.audit.domain.secondary.inmemory

import mayday.Resettable
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.secondary.AuditBatch
import mayday.audit.domain.secondary.AuditSink
import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.CopyOnWriteArrayList

/** Keeps every audit batch in memory. */
@TestComponent
class RecordingSink :
    AuditSink,
    Resettable {
    override val name = "recording"
    val records = CopyOnWriteArrayList<AuditRecord>()
    val lines = CopyOnWriteArrayList<String>()

    override fun reset() {
        records.clear()
        lines.clear()
    }

    override fun write(batch: AuditBatch) {
        records += batch.records
        lines += batch.lines
    }
}
