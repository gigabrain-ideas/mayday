package mayday.adapters.security

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.reactor.awaitSingle
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditContext
import mayday.identity.domain.logic.audit
import mayday.identity.domain.model.Principal
import mayday.identity.ports.primary.Identity
import mayday.infrastructure.keycloak.KeycloakClaims
import mayday.shared.domain.model.Unauthenticated
import org.springframework.beans.factory.ObjectProvider
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder
import org.springframework.stereotype.Component

/** The principal of a request. Spring Security verifies the access token; identity decides who the caller is in Mayday. */
@Component
class Callers(private val identity: Identity, private val claims: KeycloakClaims, private val decoder: ObjectProvider<ReactiveJwtDecoder>) {
    /** A token that Spring Security verified already (HTTP endpoints). */
    suspend fun of(jwt: Jwt?): Principal {
        val ctx = currentCoroutineContext()[AuditContext]
        if (jwt == null) throw Unauthenticated()
        val c = claims.of(jwt)
        val credential = when {
            c.delegationId != null -> "delegated_token"
            c.serviceAccount -> "service_account"
            else -> "access_token"
        }
        ctx?.caller = AuditActor.anonymous.copy(credential = credential)
        return identity.signIn(c).also { ctx?.caller = it.audit(credential) }
    }

    /** An `Authorization` header (gRPC metadata). */
    suspend fun of(authorization: String?): Principal {
        currentCoroutineContext()[AuditContext]?.caller = AuditActor.anonymous.copy(credential = "access_token")
        val token = authorization?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim() ?: throw Unauthenticated()
        val jwt = try {
            (decoder.ifAvailable ?: throw Unauthenticated("Sign-in is not configured")).decode(token).awaitSingle()
        } catch (e: JwtException) {
            throw Unauthenticated("Invalid token")
        }
        return of(jwt)
    }
}
