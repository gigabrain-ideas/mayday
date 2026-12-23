package mayday.audit.domain.primary

import mayday.audit.domain.model.AuditStatus

/** Only administrators read the state of the audit stream. */
interface AuditQueries {
    suspend fun status(): AuditStatus
}
