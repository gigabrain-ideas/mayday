package mayday.escalation.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class TargetKind { SCHEDULE, USER }
