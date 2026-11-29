package mayday.agents.domain.model

import kotlinx.serialization.Serializable

/** How the credential goes on the wire. API_KEY = `x-api-key` (Anthropic style), BEARER = `Authorization: Bearer` (OpenAI style). */
@Serializable
enum class AuthStyle { API_KEY, BEARER }
