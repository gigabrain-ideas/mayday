package mayday.identity.domain.services

import mayday.shared.domain.model.Forbidden
import org.aopalliance.intercept.MethodInvocation
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.authorization.AuthorizationResult
import org.springframework.security.authorization.method.HandleAuthorizationDenied
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler
import org.springframework.stereotype.Component

/** The token allows read access. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@PreAuthorize("hasAuthority('SCOPE_mayday.read')")
@HandleAuthorizationDenied(handlerClass = Denied::class)
annotation class CanRead

/** The token allows read and write access, and the caller is at least a member: viewers cannot change data. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@PreAuthorize("hasAuthority('SCOPE_mayday.read') and hasAuthority('SCOPE_mayday.write') and hasRole('MEMBER')")
@HandleAuthorizationDenied(handlerClass = Denied::class)
annotation class CanWrite

/** The token has the admin scope and the caller is an organization administrator. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@PreAuthorize("hasAuthority('SCOPE_mayday.admin') and hasRole('ADMIN')")
@HandleAuthorizationDenied(handlerClass = Denied::class)
annotation class IsAdmin

/** Method security refuses a call with the domain error, so every adapter reports it as `forbidden`. */
@Component
class Denied : MethodAuthorizationDeniedHandler {
    override fun handleDeniedInvocation(methodInvocation: MethodInvocation, authorizationResult: AuthorizationResult): Any? = throw Forbidden()
}
