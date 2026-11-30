package mayday.infrastructure.credentials


/** How the credential goes on the wire. API_KEY = `x-api-key` (Anthropic style), BEARER = `Authorization: Bearer` (OpenAI style). */
enum class AuthStyle { API_KEY, BEARER }
