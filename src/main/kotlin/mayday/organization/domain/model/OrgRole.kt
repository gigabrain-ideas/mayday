package mayday.organization.domain.model

import org.springframework.security.core.GrantedAuthority

/** The organization role, as a Spring Security role (`ROLE_<name>`). The role hierarchy puts ADMIN over MEMBER over VIEWER. */
enum class OrgRole(
    val rank: Int,
) : GrantedAuthority {
    VIEWER(0),
    MEMBER(1),
    ADMIN(2),
    ;

    override fun getAuthority() = "ROLE_$name"
}
