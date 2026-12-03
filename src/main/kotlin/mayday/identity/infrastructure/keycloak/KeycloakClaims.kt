package mayday.identity.infrastructure.keycloak

import mayday.MaydayProperties
import mayday.identity.domain.model.Credential
import mayday.identity.domain.model.IdentityClaims
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.secondary.TokenClaims
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component

/**
 * Reads [IdentityClaims] from a verified Keycloak access token. `azp` names the client; Keycloak adds `client_id` to client credentials
 * tokens (service accounts). A token that Mayday's own client exchanged belongs to an agent run.
 */
@Component
class KeycloakClaims(props: MaydayProperties, clients: ObjectProvider<OAuth2ClientProperties>) : TokenClaims {
    private val groupsClaim = props.groups.claim
    private val exchangeClient = clients.ifAvailable?.registration?.get(KeycloakDelegationTokens.REGISTRATION)?.clientId

    fun of(jwt: Jwt): IdentityClaims = read(jwt.tokenValue, jwt.claims)

    override fun read(token: String, claims: Map<String, Any?>): IdentityClaims {
        fun text(name: String) = claims[name]?.toString()
        val email = text("email")
        val client = text("azp")
        return IdentityClaims(
            externalId = "${text("iss")}|${text("sub")}",
            email = email ?: text("preferred_username") ?: text("upn"),
            emailVerified = email != null && (text("email_verified") == "true" || text("xms_edov") == "true"),
            name = text("name"),
            groups = groups(claims, groupsClaim),
            scopes = TokenScope.of(text("scope")),
            client = client,
            serviceAccount = "client_id" in claims,
            delegationId = text("jti")?.takeIf { client != null && client == exchangeClient },
            credential = Credential(token),
        )
    }

    companion object {
        /**
         * The groups at a dotted claim path, for example `realm_access.roles`. A blank path turns group sync off. A missing claim means no groups
         * (Keycloak and Entra ID leave it out). A claim in `_claim_names` (OpenID Connect Core 5.6.2, group overage) means the groups are unknown.
         */
        fun groups(claims: Map<String, Any?>, path: String): Set<String>? {
            val p = path.trim()
            if (p.isEmpty()) return null
            if ((claims["_claim_names"] as? Map<*, *>)?.containsKey(p.substringBefore('.')) == true) return null
            var node: Any? = claims
            for (part in p.split('.')) node = (node as? Map<*, *>)?.get(part)
            return when (val v = node) {
                null -> emptySet()
                is Collection<*> -> v.mapNotNull { it?.toString()?.trim()?.ifEmpty { null } }.toSet()
                is String -> v.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                else -> null
            }
        }
    }
}
