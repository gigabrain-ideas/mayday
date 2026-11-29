package mayday.incidents.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class PostmortemStatus { DRAFT, IN_REVIEW, PUBLISHED }
