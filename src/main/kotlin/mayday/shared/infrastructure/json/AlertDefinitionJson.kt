package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertDefinitionInput

@Serializable
data class AlertDefinitionJson(
    val id: String,
    val name: String,
    val teamIds: List<String>,
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    val groupBy: List<String> = emptyList(),
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long,
)

fun AlertDefinition.toJson() = AlertDefinitionJson(id, name, teamIds, source, labels, groupBy, createdAt, updatedAt, version)

@Serializable
data class AlertDefinitionInputJson(
    val name: String = "",
    val teamIds: List<String> = emptyList(),
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    val groupBy: List<String> = emptyList(),
)

fun AlertDefinitionInputJson.toDomain() = AlertDefinitionInput(name, teamIds, source, labels, groupBy)
