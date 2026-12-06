package mayday.audit.infrastructure

import mayday.audit.domain.model.AUDIT_SCHEMA
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.model.AuditSource
import mayday.shared.domain.model.Ids
import mayday.shared.domain.services.Crypto
import mayday.shared.infrastructure.json.JSON
import java.time.Instant

object AuditChain {
    /** The audit key: MAYDAY_AUDIT_KEY, else derived from MAYDAY_SECRET_KEY. */
    fun key(
        secretKey: String,
        auditKey: String = "",
    ): ByteArray =
        if (auditKey.isNotEmpty()) auditKey.toByteArray() else Crypto.hmac(secretKey.toByteArray(), "mayday-audit-v1".toByteArray())

    fun hash(
        key: ByteArray,
        record: AuditRecord,
    ): String =
        Crypto.hex(Crypto.hmac(key, JSON.encodeToString(AuditRecordLine.serializer(), record.copy(hash = null).toLine()).toByteArray()))

    data class Problem(
        val instance: String,
        val seq: Long,
        val problem: String,
    )

    data class Report(
        val records: Int,
        val instances: Map<String, LongRange>,
        val problems: List<Problem>,
        val unreadable: Int,
    ) {
        val ok get() = problems.isEmpty() && unreadable == 0
    }

    /**
     * Checks every record's hash, the links between records and gaps in the sequence, per instance.
     * The lines can come in any order (for example from a SIEM export). A chain that does not start at 1 is not a problem:
     * the export can begin in the middle.
     */
    fun verify(
        lines: Sequence<String>,
        key: ByteArray,
    ): Report {
        var unreadable = 0
        val byInstance = HashMap<String, MutableList<AuditRecord>>()
        var count = 0
        for (line in lines) {
            if (line.isBlank()) continue
            val r = runCatching { JSON.decodeFromString(AuditRecordLine.serializer(), line.trim()).toDomain() }.getOrNull()
            if (r == null || r.schema != AUDIT_SCHEMA) {
                unreadable++
                continue
            }
            byInstance.getOrPut(r.instance) { ArrayList() } += r
            count++
        }
        val problems = ArrayList<Problem>()
        val ranges = LinkedHashMap<String, LongRange>()
        for ((instance, records) in byInstance.toSortedMap()) {
            records.sortBy { it.seq }
            ranges[instance] = records.first().seq..records.last().seq
            var before: AuditRecord? = null
            for (r in records) {
                if (r.hash !=
                    hash(key, r)
                ) {
                    problems += Problem(instance, r.seq, "hash does not match: the record was changed or the key is wrong")
                }
                if (r.seq == 1L && r.prev.isNotEmpty()) problems += Problem(instance, r.seq, "first record has a previous hash")
                val b = before
                if (b != null) {
                    when {
                        r.seq == b.seq -> problems += Problem(instance, r.seq, "duplicate sequence number")
                        r.seq > b.seq + 1 -> problems += Problem(instance, r.seq, "records ${b.seq + 1} to ${r.seq - 1} are missing")
                        r.prev != b.hash -> problems += Problem(instance, r.seq, "previous hash does not match record ${b.seq}")
                    }
                }
                before = r
            }
        }
        return Report(count, ranges, problems, unreadable)
    }
}

/** Numbers the records of one instance and links each record to the previous one by its hash. One writer uses it at a time. */
class HashChain(
    private val instance: String,
    private val key: ByteArray,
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
        val h = AuditChain.hash(key, r)
        prev = h
        return r.copy(hash = h)
    }
}
