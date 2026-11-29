package mayday.identity.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class IssuedToken(val token: ApiToken, val secret: String)
