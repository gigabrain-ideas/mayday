package mayday.agents.domain.model

import kotlinx.serialization.Serializable

/** How the client secret goes to the token endpoint: BASIC = `client_secret_basic` (RFC 6749 2.3.1), POST = `client_secret_post`. */
@Serializable
enum class ClientAuth { BASIC, POST }
