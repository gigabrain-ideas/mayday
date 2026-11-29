package mayday.identity.domain.logic

import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.shared.domain.model.ActorKind
import mayday.identity.domain.model.ApiToken
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.model.User

fun User.auditParty() = AuditParty("user", id, name, email)
fun User.target() = AuditTarget("user", id, name)
internal fun User.principalActor(credential: String) = AuditActor(auditParty(), role = orgRole.name, credential = credential)
internal fun ApiToken.target() = AuditTarget("token", id, name)
internal fun Set<TokenScope>.lowercase() = map { it.name.lowercase() }.sorted().joinToString(",")
internal fun ApiToken.auditDetails() = buildMap {
    put("owner", "${ownerKind.name.lowercase()}:$ownerId")
    put("prefix", prefix)
    put("scopes", scopes.lowercase())
    expiresAt?.let { put("expiresAt", it.toString()) }
}

internal fun changes(before: User, after: User): Map<String, String> = buildMap {
    if (before.name != after.name) put("name", after.name)
    if (before.orgRole != after.orgRole) { put("role.from", before.orgRole.name); put("role.to", after.orgRole.name) }
    if (before.disabled != after.disabled) put("disabled", after.disabled.toString())
    val added = after.teams.keys - before.teams.keys
    val removed = before.teams.keys - after.teams.keys
    val changed = after.teams.filter { (k, v) -> before.teams[k] != null && before.teams[k] != v }
    if (added.isNotEmpty()) put("teams.added", added.joinToString(",") { "$it:${after.teams[it]}" })
    if (removed.isNotEmpty()) put("teams.removed", removed.joinToString(","))
    if (changed.isNotEmpty()) put("teams.changed", changed.entries.joinToString(",") { "${it.key}:${it.value}" })
    if (before.projectAdmin != after.projectAdmin) put("projectAdmin", after.projectAdmin.sorted().joinToString(","))
}

/** The principal as the audit stream shows it: the actor and, when an agent acts for a person, that person. */
fun Principal.audit(credential: String? = null) = AuditActor(
    actor = when (actor.kind) {
        ActorKind.USER -> user?.auditParty() ?: AuditParty("user", actor.id, actor.name)
        ActorKind.AGENT -> AuditParty("agent", actor.id, actor.name)
        ActorKind.SYSTEM -> AuditParty.system
    },
    onBehalfOf = if (isDelegated) user?.auditParty() else null,
    role = role.name,
    scopes = scopes.map { it.name.lowercase() }.sorted(),
    runId = runId,
    credential = credential,
)
