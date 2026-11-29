package mayday.infrastructure.audit

import kotlinx.serialization.Serializable
import mayday.audit.domain.model.AuditSource

@Serializable
data class AuditSourceLine(
    val channel: String,
    val ip: String? = null,
    val forwardedFor: String? = null,
    val userAgent: String? = null,
)

fun AuditSource.toLine() = AuditSourceLine(channel = channel, ip = ip, forwardedFor = forwardedFor, userAgent = userAgent)

fun AuditSourceLine.toDomain() = AuditSource(channel = channel, ip = ip, forwardedFor = forwardedFor, userAgent = userAgent)
