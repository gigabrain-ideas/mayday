package mayday.identity.domain.model


data class IssuedToken(val token: ApiToken, val secret: String)
