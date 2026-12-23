package mayday.audit.domain.model

/** The state of the audit stream of one [instance]. [reads]: the stream also records read calls. */
data class AuditStatus(
    val instance: String,
    val reads: Boolean,
    val stats: AuditStats,
)
