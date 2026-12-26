package mayday.audit.domain.services

import mayday.audit.domain.model.AUDIT_SCHEMA
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditProblem
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.model.AuditReport
import mayday.audit.domain.model.AuditSource
import mayday.audit.domain.primary.AuditVerification
import mayday.audit.domain.secondary.AuditRecordCodec
import mayday.shared.domain.model.Ids
import mayday.shared.domain.services.Crypto
import org.springframework.stereotype.Service
import java.time.Instant

@Service
class AuditChain(
    private val codec: AuditRecordCodec,
) : AuditVerification {
    override fun key(
        secretKey: String,
        auditKey: String,
    ): ByteArray =
        if (auditKey.isNotEmpty()) auditKey.toByteArray() else Crypto.hmac(secretKey.toByteArray(), "mayday-audit-v1".toByteArray())

    override fun verify(
        lines: Sequence<String>,
        key: ByteArray,
    ): AuditReport {
        var unreadable = 0
        val byInstance = HashMap<String, MutableList<AuditRecord>>()
        var count = 0
        val problems = ArrayList<AuditProblem>()
        for (line in lines) {
            if (line.isBlank()) continue
            val r = codec.decode(line)
            if (r == null || r.schema != AUDIT_SCHEMA) {
                unreadable++
                continue
            }
            byInstance.getOrPut(r.instance) { ArrayList() } += r
            count++
            if (codec.hasRepeatedKey(line)) {
                problems += AuditProblem(r.instance, r.seq, "a key is there two times: the record was changed")
            }
        }
        val ranges = LinkedHashMap<String, LongRange>()
        for ((instance, records) in byInstance.toSortedMap()) {
            records.sortBy { it.seq }
            ranges[instance] = records.first().seq..records.last().seq
            var before: AuditRecord? = null
            for (r in records) {
                if (r.hash != codec.hash(key, r)) {
                    problems += AuditProblem(instance, r.seq, "hash does not match: the record was changed or the key is wrong")
                }
                if (r.seq == 1L && r.prev.isNotEmpty()) problems += AuditProblem(instance, r.seq, "first record has a previous hash")
                val b = before
                if (b != null) {
                    when {
                        r.seq == b.seq -> problems += AuditProblem(instance, r.seq, "duplicate sequence number")
                        r.seq > b.seq + 1 -> problems += AuditProblem(instance, r.seq, "records ${b.seq + 1} to ${r.seq - 1} are missing")
                        r.prev != b.hash -> problems += AuditProblem(instance, r.seq, "previous hash does not match record ${b.seq}")
                    }
                }
                before = r
            }
        }
        return AuditReport(count, ranges, problems, unreadable)
    }
}

/** HMAC-SHA256 over the line of the record without its hash. */
fun AuditRecordCodec.hash(
    key: ByteArray,
    record: AuditRecord,
): String = Crypto.hex(Crypto.hmac(key, encode(record.copy(hash = null)).toByteArray()))

/** Numbers the records of one instance and links each record to the previous one by its hash. One writer uses it at a time. */
class HashChain(
    private val instance: String,
    private val key: ByteArray,
    private val codec: AuditRecordCodec,
) {
    private var seq = 0L
    private var prev = ""

    fun append(
        entry: AuditEntry,
        time: Instant,
        traceId: String?,
    ): AuditRecord {
        val a = entry.by
        val r =
            AuditRecord(
                id = Ids.new().toString(),
                time = time,
                instance = instance,
                seq = ++seq,
                category = entry.category,
                action = entry.action,
                outcome = entry.outcome,
                reason = entry.reason,
                actor = a.actor,
                onBehalfOf = a.onBehalfOf,
                role = a.role,
                scopes = a.scopes,
                runId = a.runId?.toString(),
                credential = a.credential,
                target = entry.target,
                teams = entry.teams.map { it.toString() },
                source = entry.source ?: AuditSource.internal,
                traceId = traceId,
                details = entry.details,
                prev = prev,
            )
        val h = codec.hash(key, r)
        prev = h
        return r.copy(hash = h)
    }
}
