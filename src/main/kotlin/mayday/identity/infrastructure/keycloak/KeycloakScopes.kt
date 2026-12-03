package mayday.identity.infrastructure.keycloak

import mayday.identity.domain.model.TokenScope

/** OAuth scopes of the Keycloak client scopes that grant Mayday access. Each one also puts Mayday in the token audience. */
object KeycloakScopes {
    private val names = mapOf(
        TokenScope.READ to "mayday.read",
        TokenScope.WRITE to "mayday.write",
        TokenScope.ADMIN to "mayday.admin",
        TokenScope.ALERTS_INGEST to "mayday.alerts",
        TokenScope.SCIM to "mayday.scim",
    )
    private val byName = names.entries.associate { (k, v) -> v to k }

    fun of(scope: String?): Set<TokenScope> = scope.orEmpty().split(' ').mapNotNull { byName[it] }.toSet()

    fun names(scopes: Set<TokenScope>): Set<String> = scopes.mapNotNull { names[it] }.toSet()
}
