package mayday.runbooks.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class RunbookStatus { DRAFT, APPROVED, REVOKED }
