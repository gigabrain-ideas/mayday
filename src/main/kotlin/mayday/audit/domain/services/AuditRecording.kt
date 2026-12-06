package mayday.audit.domain.services

import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.model.auditContext
import mayday.audit.domain.primary.AuditTrail
import java.util.UUID

/** Records with the request source of the current coroutine. */
suspend fun AuditTrail.record(
    category: AuditCategory,
    action: String,
    by: AuditActor,
    target: AuditTarget? = null,
    details: Map<String, String> = emptyMap(),
    teams: List<UUID> = emptyList(),
    outcome: AuditOutcome = AuditOutcome.SUCCESS,
    reason: String? = null,
) {
    val ctx = auditContext()
    val caller = ctx?.caller
    val actor =
        if (by.credential == null && caller?.credential != null &&
            caller.actor.id == by.actor.id
        ) {
            by.copy(credential = caller.credential)
        } else {
            by
        }
    emit(AuditEntry(category, action, actor, outcome, target, teams, details, reason, ctx?.source))
}
