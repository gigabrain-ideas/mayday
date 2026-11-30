package mayday.infrastructure.credentials


/** How the client secret goes to the token endpoint: BASIC = `client_secret_basic` (RFC 6749 2.3.1), POST = `client_secret_post`. */
enum class ClientAuth { BASIC, POST }
