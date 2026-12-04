package mayday.identity.domain.services

import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.withContext
import mayday.audit.domain.model.AuditActor
import mayday.identity.domain.model.Principal
import mayday.shared.domain.model.Unauthenticated
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The Spring Security authentication of a Mayday caller. [credential] names how the caller proved itself, for the audit stream.
 * [expiresAt] is the end of the access token: long-lived calls end there.
 */
class CallerToken(private val caller: Principal, val credential: String? = null, val expiresAt: Instant? = null) : AbstractAuthenticationToken(caller.authorities) {
    init { isAuthenticated = true }

    override fun getPrincipal(): Principal = caller
    override fun getCredentials(): Any? = null
    fun audit(): AuditActor = caller.audit(credential)
    fun requireUnexpired(now: Instant) { if (expiresAt?.isAfter(now) == false) throw Unauthenticated("The token expired") }
}

/** The principal of the current call, from the Spring Security context. */
fun caller(): Principal = SecurityContextHolder.getContext().authentication?.principal as? Principal ?: throw Unauthenticated()

/** The principal of the current call, or null when the call has none. */
fun callerOrNull(): Principal? = SecurityContextHolder.getContext().authentication?.principal as? Principal

/** Runs [block] as [principal]. Method security and [caller] see it on every thread that runs the coroutine. */
suspend fun <T> asCaller(principal: Principal, block: suspend () -> T): T = asCaller(CallerToken(principal), block)

suspend fun <T> asCaller(token: CallerToken, block: suspend () -> T): T = withContext(CallerContext(token)) { block() }

/** Puts the Spring Security context of a coroutine on each thread that resumes it, and restores the thread's own context after. */
class CallerContext(private val token: Authentication) : ThreadContextElement<SecurityContext>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CallerContext>

    override fun updateThreadContext(context: CoroutineContext): SecurityContext {
        val previous = SecurityContextHolder.getContext()
        SecurityContextHolder.setContext(SecurityContextImpl(token))
        return previous
    }

    override fun restoreThreadContext(context: CoroutineContext, oldState: SecurityContext) = SecurityContextHolder.setContext(oldState)
}
