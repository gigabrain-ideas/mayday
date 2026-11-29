package mayday.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.IssuedToken

@Serializable
data class IssuedTokenJson(
    val token: ApiTokenJson,
    val secret: String,
)

fun IssuedToken.toJson() = IssuedTokenJson(token = token.toJson(), secret = secret)
