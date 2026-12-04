package mayday.organization.domain.model

import org.springframework.security.oauth2.jwt.Jwt

/**
 * The claims of a verified access token that sign-in reads. `azp` names the OAuth client. Keycloak adds `client_id` to client credentials
 * tokens (service accounts). Entra ID marks a verified email with `xms_edov`.
 */
val Jwt.externalId: String get() = "${getClaimAsString("iss")}|$subject"

val Jwt.email: String? get() = getClaimAsString("email") ?: getClaimAsString("preferred_username") ?: getClaimAsString("upn")

val Jwt.emailVerified: Boolean
    get() = getClaimAsString("email") != null && (getClaimAsString("email_verified") == "true" || getClaimAsString("xms_edov") == "true")

val Jwt.displayName: String? get() = getClaimAsString("name")

val Jwt.scopes: Set<TokenScope> get() = TokenScope.of(getClaimAsString("scope"))

val Jwt.client: String? get() = getClaimAsString("azp")

val Jwt.serviceAccount: Boolean get() = hasClaim("client_id")

/** The client of an integration token: client credentials with only the alert scope. */
val Jwt.integrationClient: String? get() = client?.takeIf { serviceAccount && scopes == Principal.INTEGRATION }

/**
 * The groups at a dotted claim [path], for example `realm_access.roles`. A blank path turns group sync off. A missing claim means no groups
 * (Keycloak and Entra ID leave it out). A claim in `_claim_names` (OpenID Connect Core 5.6.2, group overage) means the groups are unknown.
 */
fun groups(
    claims: Map<String, Any?>,
    path: String,
): Set<String>? {
    val p = path.trim()
    if (p.isEmpty()) return null
    if ((claims["_claim_names"] as? Map<*, *>)?.containsKey(p.substringBefore('.')) == true) return null
    var node: Any? = claims
    for (part in p.split('.')) node = (node as? Map<*, *>)?.get(part)
    return when (val v = node) {
        null -> {
            emptySet()
        }

        is Collection<*> -> {
            v.mapNotNull { it?.toString()?.trim()?.ifEmpty { null } }.toSet()
        }

        is String -> {
            v
                .split(',', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }

        else -> {
            null
        }
    }
}
