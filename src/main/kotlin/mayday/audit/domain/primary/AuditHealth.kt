package mayday.audit.domain.primary

import mayday.audit.domain.model.AuditStats

/** The health of the audit stream: the counters of the lanes and of each sink. */
interface AuditHealth {
    val instance: String
    val reads: Boolean

    fun stats(): AuditStats
}
