package mayday.shared.infrastructure.json

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import mayday.agents.domain.model.AlertSubject
import mayday.agents.domain.model.IncidentSubject
import mayday.agents.domain.model.RunSubject

fun RunSubject.toJson(): JsonObject =
    buildJsonObject {
        when (val s = this@toJson) {
            is IncidentSubject -> {
                put("kind", "incident")
                put("incident", JSON.encodeToJsonElement(s.incident.toJson()))
                put("timeline", JSON.encodeToJsonElement(s.timeline.map { it.toJson() }))
            }

            is AlertSubject -> {
                put("kind", "alert")
                put("alert", JSON.encodeToJsonElement(s.alert.toJson()))
            }
        }
        runbook?.let { put("runbook", JSON.encodeToJsonElement(it.toJson())) }
    }
