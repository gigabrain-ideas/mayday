package mayday.audit.domain.primary

import mayday.audit.domain.model.AuditReport

/** Checks an exported audit stream for changed, missing and forged records. */
interface AuditVerification {
    /** The audit key: [auditKey] (MAYDAY_AUDIT_KEY), else derived from [secretKey] (MAYDAY_SECRET_KEY). */
    fun key(
        secretKey: String,
        auditKey: String = "",
    ): ByteArray

    /**
     * Checks every record's hash, the links between records and gaps in the sequence, per instance.
     * The lines can come in any order (for example from a SIEM export). A chain that does not start at 1 is not a problem:
     * the export can begin in the middle.
     */
    fun verify(
        lines: Sequence<String>,
        key: ByteArray,
    ): AuditReport
}
