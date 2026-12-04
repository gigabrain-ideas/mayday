package mayday.audit.domain.primary

import mayday.audit.domain.model.AuditEntry

/** The recording port of the bounded contexts. [emit] never blocks and never throws. */
interface AuditTrail {
    fun emit(entry: AuditEntry)

    companion object {
        val none: AuditTrail =
            object : AuditTrail {
                override fun emit(entry: AuditEntry) = Unit
            }
    }
}
