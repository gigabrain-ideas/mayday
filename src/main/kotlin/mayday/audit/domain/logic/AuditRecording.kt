package mayday.audit.domain.logic

import kotlinx.coroutines.currentCoroutineContext
import mayday.audit.domain.model.*
import mayday.audit.ports.primary.AuditTrail

/** Records with the request source of the current coroutine. */
suspend fun AuditTrail.record(
    category: AuditCategory,
    action: String,
    by: AuditActor,
    target: AuditTarget? = null,
    details: Map<String, String> = emptyMap(),
    teams: List<String> = emptyList(),
    outcome: AuditOutcome = AuditOutcome.SUCCESS,
    reason: String? = null,
) {
    val ctx = currentCoroutineContext()[AuditContext]
    val caller = ctx?.caller
    val actor = if (by.credential == null && caller?.credential != null && caller.actor.id == by.actor.id) by.copy(credential = caller.credential) else by
    emit(AuditEntry(category, action, actor, outcome, target, teams, details, reason, ctx?.source))
}

