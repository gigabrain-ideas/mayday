package mayday.audit.infrastructure

import kotlinx.serialization.Serializable
import mayday.audit.domain.model.AuditParty

@Serializable
data class AuditPartyLine(
    val type: String,
    val id: String,
    val name: String? = null,
    val email: String? = null,
)

fun AuditParty.toLine() = AuditPartyLine(type = type, id = id, name = name, email = email)

fun AuditPartyLine.toDomain() = AuditParty(type = type, id = id, name = name, email = email)
