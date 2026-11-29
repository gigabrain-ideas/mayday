package mayday.infrastructure.tokens

import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import mayday.identity.domain.model.DelegationClaims
import mayday.identity.domain.model.TokenScope
import mayday.identity.ports.secondary.DelegationTokens
import org.springframework.stereotype.Component

/** Delegation tokens as signed JWTs (RFC 8693 act claim), so agents can read them with any JWT library. */
@Component
class JwtDelegationTokens(private val signer: TokenSigner) : DelegationTokens {
    override fun sign(claims: DelegationClaims): String = signer.sign(buildJsonObject {
        put("iss", "mayday")
        put("typ", "obo")
        put("sub", claims.userId)
        put("act", buildJsonObject { put("sub", "agent:${claims.agentId}") })
        if (claims.runId != null) put("run", claims.runId)
        put("scope", claims.scopes.joinToString(" ") { it.name.lowercase() })
        put("iat", claims.issuedAt.epochSecond)
        put("exp", claims.expiresAt.epochSecond)
    })

    override fun read(token: String): DelegationClaims? {
        val c = signer.verify(token) ?: return null
        if (c["typ"]?.jsonPrimitive?.content != "obo") return null
        val exp = c["exp"]?.jsonPrimitive?.long ?: return null
        val user = c["sub"]?.jsonPrimitive?.content ?: return null
        val agent = (c["act"] as? JsonObject)?.get("sub")?.jsonPrimitive?.content?.removePrefix("agent:") ?: return null
        val scopes = c["scope"]?.jsonPrimitive?.content.orEmpty().split(' ')
            .mapNotNull { s -> TokenScope.entries.firstOrNull { it.name.equals(s, true) } }.toSet()
        val iat = (c["iat"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0
        return DelegationClaims(user, agent, (c["run"] as? JsonPrimitive)?.content, scopes, Instant.ofEpochSecond(iat), Instant.ofEpochSecond(exp))
    }
}
