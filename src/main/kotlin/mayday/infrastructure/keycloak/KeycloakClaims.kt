package mayday.infrastructure.keycloak

import mayday.identity.domain.model.Credential
import mayday.identity.domain.model.IdentityClaims
import mayday.MaydayProperties
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component

/**
 * Reads [IdentityClaims] from a verified Keycloak access token. `azp` names the client; Keycloak adds `client_id` to client credentials
 * tokens (service accounts). A token that Mayday's own client exchanged belongs to an agent run.
 */
@Component
class KeycloakClaims(props: MaydayProperties, clients: ObjectProvider<OAuth2ClientProperties>) {
    private val groupsClaim = props.groups.claim
    private val exchangeClient = clients.ifAvailable?.registration?.get(KeycloakDelegationTokens.REGISTRATION)?.clientId

    fun of(jwt: Jwt): IdentityClaims {
        val email = jwt.getClaimAsString("email")
        val client = jwt.getClaimAsString("azp")
        return IdentityClaims(
            externalId = "${jwt.issuer}|${jwt.subject}",
            email = email ?: jwt.getClaimAsString("preferred_username") ?: jwt.getClaimAsString("upn"),
            emailVerified = email != null && (jwt.claims["email_verified"]?.toString() == "true" || jwt.claims["xms_edov"]?.toString() == "true"),
            name = jwt.getClaimAsString("name"),
            groups = groups(jwt.claims, groupsClaim),
            scopes = KeycloakScopes.of(jwt.getClaimAsString("scope")),
            client = client,
            serviceAccount = jwt.hasClaim("client_id"),
            delegationId = jwt.id?.takeIf { client != null && client == exchangeClient },
            credential = Credential(jwt.tokenValue),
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
