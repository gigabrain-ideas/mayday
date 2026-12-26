package mayday.audit.domain.services

import mayday.audit.domain.model.AuditStatus
import mayday.audit.domain.primary.AuditHealth
import mayday.audit.domain.primary.AuditQueries
import mayday.organization.domain.services.IsAdmin
import org.springframework.stereotype.Service

@Service
class AuditQueryService(
    private val health: AuditHealth,
) : AuditQueries {
    @IsAdmin
    override suspend fun status() = AuditStatus(health.instance, health.reads, health.stats())
}
