package mayday.organization.domain.model

import org.springframework.security.core.GrantedAuthority

/**
 * The OAuth scopes that grant Mayday access, as Spring Security authorities. [authority] is `SCOPE_<scope>`, the form that
 * Spring Security gives the scopes of a JWT.
 */
enum class TokenScope(
    val scope: String,
) : GrantedAuthority {
    READ("mayday.read"),
    WRITE("mayday.write"),
    ADMIN("mayday.admin"),
    ALERTS_INGEST("mayday.alerts"),
    SCIM("mayday.scim"),
    ;

    override fun getAuthority() = "SCOPE_$scope"

    companion object {
        private val byScope = entries.associateBy { it.scope }

        /** The Mayday scopes in a space-separated OAuth `scope` value. Other scopes are ignored. */
        fun of(scope: String?): Set<TokenScope> =
            scope
                .orEmpty()
                .split(' ')
                .mapNotNull { byScope[it] }
                .toSet()
    }
}
