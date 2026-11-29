package mayday.identity.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class TokenScope { READ, WRITE, ADMIN, ALERTS_INGEST, SCIM }
