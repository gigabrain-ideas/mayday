package mayday.chat.application

import jakarta.servlet.http.HttpServletRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditContext
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.primary.AuditTrail
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.CallerToken
import mayday.organization.domain.primary.asCaller
import mayday.shared.application.http.AuditFilter
import mayday.shared.domain.model.DomainException
import mayday.shared.infrastructure.chat.ChatException
import org.springframework.beans.factory.DisposableBean
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.time.Duration.Companion.seconds

/**
 * Runs what a person asked for in a chat after the chat product got its answer. A chat product waits only some seconds and then tells the
 * person that the app failed, but an incident pages people through every channel before it returns.
 */
@Component
class ChatWork(
    private val audit: AuditTrail,
) : DisposableBean {
    private val log = Logger.getLogger("mayday.chat")
    private val work = SupervisorJob()
    private val scope = CoroutineScope(work + Dispatchers.Default)

    /** Runs [act] as the person that [principal] finds, writes the audit record with the outcome, and tells the person. */
    fun <T> run(
        request: HttpServletRequest,
        principal: suspend () -> Principal,
        act: suspend () -> T,
        show: suspend (T) -> Unit,
        refuse: suspend (String) -> Unit,
    ) {
        val context = request.getAttribute(AuditFilter.CONTEXT) as AuditContext
        val action = "http:${request.method} ${request.requestURI}"
        request.setAttribute(AuditFilter.RECORDED_LATER, true)
        scope.launch(context) {
            var refusal: String? = null
            val tell: suspend () -> Unit =
                try {
                    val token = CallerToken(principal(), context.source.channel)
                    context.caller = token.audit()
                    val result = asCaller(token, act)
                    suspend { show(result) }
                } catch (e: DomainException) {
                    refusal = e.code
                    suspend { refuse(e.message.orEmpty()) }
                } catch (e: ChatException) {
                    log.log(Level.WARNING, "${e.product} did not tell who the person is", e)
                    refusal = "unavailable"
                    suspend { refuse("${e.product} did not answer Mayday. Nothing changed. Try again.") }
                } catch (e: Exception) {
                    log.log(Level.SEVERE, "A chat request failed", e)
                    refusal = "internal"
                    suspend { refuse("Mayday could not do this. Look at the alert or the incident in Mayday before you try again.") }
                }
            audit.emit(
                AuditEntry(
                    AuditCategory.AUTHORIZATION,
                    action,
                    context.caller ?: AuditActor.anonymous,
                    AuditOutcome.of(refusal),
                    reason = refusal,
                    source = context.source,
                ),
            )
            try {
                tell()
            } catch (e: ChatException) {
                log.log(Level.WARNING, "${e.product} did not show the result", e)
            }
        }
    }

    /** A shutdown lets the work that the chat product already heard "OK" for finish. */
    override fun destroy() =
        runBlocking {
            work.complete()
            withTimeoutOrNull(SHUTDOWN_WAIT) { work.join() }
            work.cancel()
        }

    private companion object {
        val SHUTDOWN_WAIT = 10.seconds
    }
}

private const val MAX_BODY = 1024 * 1024

/** The bytes as the chat product sent them, 1 MiB at most. */
fun HttpServletRequest.chatBody(): ByteArray =
    inputStream.readNBytes(MAX_BODY + 1).also {
        if (it.size > MAX_BODY) throw ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The request is too large")
    }
