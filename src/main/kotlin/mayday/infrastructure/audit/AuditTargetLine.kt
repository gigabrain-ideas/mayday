package mayday.infrastructure.audit

import kotlinx.serialization.Serializable
import mayday.audit.domain.model.AuditTarget

@Serializable
data class AuditTargetLine(
    val type: String,
    val id: String,
    val name: String? = null,
)

fun AuditTarget.toLine() = AuditTargetLine(type = type, id = id, name = name)

fun AuditTargetLine.toDomain() = AuditTarget(type = type, id = id, name = name)
