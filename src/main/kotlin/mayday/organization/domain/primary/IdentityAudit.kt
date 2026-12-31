package mayday.organization.domain.primary

import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.User
import mayday.shared.domain.model.ActorKind

fun User.auditParty() = AuditParty("user", id, name, email)

fun User.target() = AuditTarget("user", id, name)

/** The principal as the audit stream shows it: the actor and, when an agent acts for a person, that person. */
fun Principal.audit(credential: String? = null) =
    AuditActor(
        actor =
            when (actor.kind) {
                ActorKind.USER -> user?.auditParty() ?: AuditParty("user", actor.ref, actor.name)
                ActorKind.AGENT -> AuditParty("agent", actor.ref, actor.name)
                ActorKind.SYSTEM -> AuditParty.system
                ActorKind.INTEGRATION -> AuditParty("integration", actor.ref, actor.name)
            },
        onBehalfOf = if (isDelegated) user?.auditParty() else null,
        role = role.name,
        scopes = scopes.map { it.name.lowercase() }.sorted(),
        runId = runId,
        credential = credential,
    )
