package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.AlertDefinition
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class AlertDefinitionDocument(
    val id: Id,
    val name: String,
    val teamIds: List<Id>,
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    val groupBy: List<String> = emptyList(),
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun AlertDefinition.toDocument() = AlertDefinitionDocument(id, name, teamIds, source, labels, groupBy, createdAt, updatedAt, version)

fun AlertDefinitionDocument.toDomain() = AlertDefinition(id, name, teamIds, source, labels, groupBy, createdAt, updatedAt, version)
