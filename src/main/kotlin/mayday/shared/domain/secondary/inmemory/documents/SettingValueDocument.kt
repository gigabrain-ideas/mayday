package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.ORG_ID
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.shared.infrastructure.json.Ts
import java.util.UUID

@Serializable
data class SettingValueDocument(
    val scope: Scope,
    /** [ORG_ID] for the organization. */
    val scopeId: String,
    val key: String,
    val value: String,
    val enforcement: Enforcement = Enforcement.NONE,
    val exception: Boolean = false,
    val updatedBy: ActorDocument,
    val updatedAt: Ts,
)

fun SettingValue.toDocument() =
    SettingValueDocument(
        scope = scope,
        scopeId = scopeId?.toString() ?: ORG_ID,
        key = key,
        value = value,
        enforcement = enforcement,
        exception = exception,
        updatedBy = updatedBy.toDocument(),
        updatedAt = updatedAt,
    )

fun SettingValueDocument.toDomain() =
    SettingValue(
        scope = scope,
        scopeId = scopeId.takeIf { it != ORG_ID }?.let(UUID::fromString),
        key = key,
        value = value,
        enforcement = enforcement,
        exception = exception,
        updatedBy = updatedBy.toDomain(),
        updatedAt = updatedAt,
    )
