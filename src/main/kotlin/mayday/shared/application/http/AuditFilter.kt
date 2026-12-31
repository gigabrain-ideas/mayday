package mayday.shared.application.http

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditContext
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditSource
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.organization.domain.primary.CallerToken
import mayday.shared.domain.secondary.Telemetry
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerMapping

/**
 * Records each request to the HTTP API (MCP transport, alert intake, SCIM, Slack commands) with its caller and the result.
 * It runs outside Spring Security, so it records refused tokens too. [AuditContext.current] holds the context on the request thread, and context propagation
 * ([AuditContextAccessor]) gives it to the handler coroutine.
 * A suspend handler answers in an async dispatch, so the record is made when the last dispatch ends.
 */
@Component
@Order(SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1)
class AuditFilter(
    private val audit: AuditTrail,
    private val telemetry: Telemetry,
) : OncePerRequestFilter() {
    override fun shouldNotFilterAsyncDispatch() = false

    override fun shouldNotFilter(request: HttpServletRequest) = AUDITED.none { it.matches(request) }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val ctx = request.getAttribute(CONTEXT) as? AuditContext ?: start(request)
        var failed = false
        AuditContext.current.set(ctx)
        try {
            chain.doFilter(request, response)
        } catch (e: Exception) {
            failed = true
            throw e
        } finally {
            AuditContext.current.remove()
            if (!request.isAsyncStarted &&
                request.getAttribute(RECORDED_LATER) == null
            ) {
                runCatching { record(request, response, ctx, failed) }
            }
        }
    }

    private fun start(request: HttpServletRequest): AuditContext {
        val channel =
            when {
                MCP.matches(request) -> "mcp"
                SCIM.matches(request) -> "scim"
                SLACK.matches(request) -> "slack"
                MSTEAMS.matches(request) -> "msteams"
                else -> "http"
            }
        val ctx =
            AuditContext(
                AuditSource(
                    channel,
                    request.remoteAddr,
                    request.getHeader("X-Forwarded-For")?.take(300),
                    request.getHeader("User-Agent")?.take(300),
                ),
            )
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) ctx.caller = AuditActor.anonymous.copy(credential = "access_token")
        request.setAttribute(CONTEXT, ctx)
        request.setAttribute(TRACE_ID, telemetry.currentTraceId().ifEmpty { null })
        return ctx
    }

    private fun record(
        request: HttpServletRequest,
        response: HttpServletResponse,
        ctx: AuditContext,
        failed: Boolean,
    ) {
        val method = request.method
        val status = if (failed && response.status < 400) 500 else response.status
        val pattern =
            request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)?.toString()
                ?: request.requestURI.removePrefix(request.contextPath)

        @Suppress("UNCHECKED_CAST")
        val vars = (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) as? Map<String, String>).orEmpty()
        val reason = request.getAttribute(REASON) as? String ?: if (status >= 400) HttpErrors.codeOf(status) else null
        audit.emit(
            AuditEntry(
                category = AuditCategory.AUTHORIZATION,
                action = "http:$method $pattern",
                by = ctx.caller ?: AuditActor.anonymous,
                outcome = AuditOutcome.of(reason),
                target =
                    vars["id"]?.let {
                        AuditTarget(
                            pattern
                                .substringBefore("/{")
                                .substringAfterLast('/')
                                .lowercase()
                                .removeSuffix("s"),
                            it,
                        )
                    },
                details = mapOf("status" to status.toString()) + vars.mapKeys { "path.${it.key}" },
                reason = reason,
                source = ctx.source,
                traceId = request.getAttribute(TRACE_ID) as? String,
                read = method == "GET" || method == "HEAD" || MCP_ENDPOINT.matches(request),
            ),
        )
    }

    companion object {
        const val REASON = "mayday.audit.reason"
        const val CONTEXT = "mayday.audit.context"

        /** Set by a handler that answers before the work is done and writes the record itself, when the outcome is known. */
        const val RECORDED_LATER = "mayday.audit.recorded-later"
        private const val TRACE_ID = "mayday.audit.trace-id"

        /** The path patterns of Spring MVC, so a path that Spring decodes and serves is recorded too. */
        private val paths = PathPatternRequestMatcher.withDefaults()
        private val MCP_ENDPOINT = paths.matcher("/mcp")
        private val MCP = paths.matcher("/mcp/**")
        private val SCIM = paths.matcher("/scim/**")
        private val SLACK = paths.matcher("/slack/**")
        private val MSTEAMS = paths.matcher("/msteams/**")
        private val AUDITED = listOf(paths.matcher("/api/**"), MCP, SCIM, SLACK, MSTEAMS)
    }
}

/** Gives the audit record of the request the caller that Spring Security signed in. */
@Component
class AuditCallerFilter : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        (SecurityContextHolder.getContext().authentication as? CallerToken)?.let {
            (request.getAttribute(AuditFilter.CONTEXT) as? AuditContext)?.caller = it.audit()
        }
        chain.doFilter(request, response)
    }
}
