package mayday.audit.infrastructure

import kotlinx.serialization.Serializable
import mayday.audit.domain.model.AUDIT_SCHEMA
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditRecord
import mayday.shared.infrastructure.json.Ts

/** One line of the audit stream. The schema is stable: fields are only added. The hash covers this JSON form. */
@Serializable
data class AuditRecordLine(
    val schema: String = AUDIT_SCHEMA,
    val id: String,
    val time: Ts,
    val instance: String,
    val seq: Long,
    val category: String,
    val action: String,
    val outcome: String,
    val reason: String? = null,
    val actor: AuditPartyLine,
    val onBehalfOf: AuditPartyLine? = null,
    val role: String? = null,
    val scopes: List<String> = emptyList(),
    val runId: String? = null,
    val credential: String? = null,
    val target: AuditTargetLine? = null,
    val teams: List<String> = emptyList(),
    val source: AuditSourceLine,
    val traceId: String? = null,
    val details: Map<String, String> = emptyMap(),
    val prev: String,
    val hash: String? = null,
)

fun AuditRecord.toLine() =
    AuditRecordLine(
        schema = schema,
        id = id,
        time = time,
        instance = instance,
        seq = seq,
        category = category.name.lowercase(),
        action = action,
        outcome = outcome.name.lowercase(),
        reason = reason,
        actor = actor.toLine(),
        onBehalfOf = onBehalfOf?.toLine(),
        role = role,
        scopes = scopes,
        runId = runId,
        credential = credential,
        target = target?.toLine(),
        teams = teams,
        source = source.toLine(),
        traceId = traceId,
        details = details,
        prev = prev,
        hash = hash,
    )

fun AuditRecordLine.toDomain() =
    AuditRecord(
        schema = schema,
        id = id,
        time = time,
        instance = instance,
        seq = seq,
        category = AuditCategory.valueOf(category.uppercase()),
        action = action,
        outcome = AuditOutcome.valueOf(outcome.uppercase()),
        reason = reason,
        actor = actor.toDomain(),
        onBehalfOf = onBehalfOf?.toDomain(),
        role = role,
        scopes = scopes,
        runId = runId,
        credential = credential,
        target = target?.toDomain(),
        teams = teams,
        source = source.toDomain(),
        traceId = traceId,
        details = details,
        prev = prev,
        hash = hash,
    )
