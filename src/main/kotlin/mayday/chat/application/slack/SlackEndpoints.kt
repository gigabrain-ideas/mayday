package mayday.chat.application.slack

import jakarta.servlet.http.HttpServletRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mayday.MaydayProperties
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.Alerts
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditContext
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.primary.AuditTrail
import mayday.chat.domain.model.ChatAnswer
import mayday.chat.domain.services.ChatCommands
import mayday.chat.domain.services.answer
import mayday.organization.domain.services.CallerToken
import mayday.organization.domain.services.asCaller
import mayday.shared.application.http.AuditFilter
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.slack.ACKNOWLEDGE
import mayday.shared.infrastructure.slack.RESOLVE
import mayday.shared.infrastructure.slack.SlackButton
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.SlackException
import mayday.shared.infrastructure.slack.slackBlocks
import mayday.shared.infrastructure.slack.slackEscape
import mayday.shared.infrastructure.slack.slackLink
import mayday.shared.infrastructure.slack.text
import org.springframework.beans.factory.DisposableBean
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.net.URLDecoder
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.time.Duration.Companion.seconds

/**
 * The slash command and the buttons of the Slack app. Slack sends no access token: its signature proves the sender, and the Slack member
 * is the caller of the use case.
 *
 * Slack waits 3 seconds and then tells the person that the app failed. An incident pages people through every channel before it returns, so
 * the work runs on its own and its result comes as a message.
 */
@RestController
@ConditionalOnSlackCommands
class SlackEndpoints(
    private val signature: SlackSignature,
    private val members: SlackMembers,
    private val commands: ChatCommands,
    private val alerts: Alerts,
    private val slack: SlackClient,
    private val audit: AuditTrail,
    private val props: MaydayProperties,
) : DisposableBean {
    private val log = Logger.getLogger("mayday.slack")
    private val work = SupervisorJob()
    private val scope = CoroutineScope(work + Dispatchers.Default)

    @PostMapping("/slack/commands")
    fun command(request: HttpServletRequest): ResponseEntity<Unit> {
        val form = request.signedForm()

        suspend fun say(text: String) = slack.respond(form["response_url"].orEmpty(), text)
        return request.run(
            form["user_id"].orEmpty(),
            act = { commands.run(form["text"].orEmpty().unescape()) },
            show = { say(it.markdown()) },
            refuse = { say(slackEscape(it)) },
        )
    }

    /** A button of a page. The message then shows the state of the alert, or the reason in its thread. */
    @PostMapping("/slack/interactions")
    fun interaction(request: HttpServletRequest): ResponseEntity<Unit> {
        val payload = request.signedForm()["payload"].orEmpty().asInteraction()
        val action = (payload["actions"] as? JsonArray)?.firstOrNull() as? JsonObject
        val press: suspend () -> Alert =
            when (action?.text("action_id")) {
                ACKNOWLEDGE -> suspend { alerts.acknowledge(action.alertId()) }
                RESOLVE -> suspend { alerts.resolve(action.alertId()) }
                else -> return ResponseEntity.ok().build()
            }
        val channel = "channel" to payload.child("channel", "id")
        val message = payload.child("message", "ts")
        return request.run(
            payload.child("user", "id"),
            act = press,
            show = { alert ->
                val text = alert.answer().markdown()
                val buttons =
                    if (alert.status == AlertStatus.RESOLVED) emptyList() else listOf(SlackButton("Resolve", RESOLVE, alert.id.toString()))
                slack.call("chat.update", channel, "ts" to message, "text" to text, "blocks" to slackBlocks(text, buttons).toString())
            },
            refuse = { slack.call("chat.postMessage", channel, "thread_ts" to message, "text" to slackEscape(it)) },
        )
    }

    /** Answers Slack at once. Then runs [act] as the Slack member, writes the audit record with the outcome, and tells the person. */
    private fun <T> HttpServletRequest.run(
        slackUserId: String,
        act: suspend () -> T,
        show: suspend (T) -> Unit,
        refuse: suspend (String) -> Unit,
    ): ResponseEntity<Unit> {
        val context = getAttribute(AuditFilter.CONTEXT) as AuditContext
        val action = "http:$method $requestURI"
        setAttribute(AuditFilter.RECORDED_LATER, true)
        scope.launch(context) {
            var refusal: String? = null
            val tell: suspend () -> Unit =
                try {
                    val token = CallerToken(members.principal(slackUserId), "slack")
                    context.caller = token.audit()
                    val result = asCaller(token, act)
                    suspend { show(result) }
                } catch (e: DomainException) {
                    refusal = e.code
                    suspend { refuse(e.message.orEmpty()) }
                } catch (e: SlackException) {
                    log.log(Level.WARNING, "Slack did not tell who the person is", e)
                    refusal = "unavailable"
                    suspend { refuse("Slack did not answer Mayday. Nothing changed. Try again.") }
                } catch (e: Exception) {
                    log.log(Level.SEVERE, "A Slack request failed", e)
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
            } catch (e: SlackException) {
                log.log(Level.WARNING, "Slack did not show the result", e)
            }
        }
        return ResponseEntity.ok().build()
    }

    /** A shutdown lets the work that Slack already heard "OK" for finish. */
    override fun destroy() =
        runBlocking {
            work.complete()
            withTimeoutOrNull(SHUTDOWN_WAIT) { work.join() }
            work.cancel()
        }

    private fun ChatAnswer.markdown() = slackEscape(text) + link?.let { " " + slackLink(props.baseUrl + it.path, it.label) }.orEmpty()

    /** The signature covers the bytes as Slack sent them, so they are read before anything parses them. */
    private fun HttpServletRequest.signedForm(): Map<String, String> {
        val body = inputStream.readNBytes(MAX_BODY + 1)
        if (body.size > MAX_BODY) throw ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The request is too large")
        if (!signature.valid(getHeader("X-Slack-Request-Timestamp"), getHeader("X-Slack-Signature"), body)) {
            throw Unauthenticated("Invalid Slack signature")
        }
        return body.decodeToString().split('&').associate { field ->
            field.substringBefore('=').decode() to field.substringAfter('=', "").decode()
        }
    }

    private fun String.decode() = URLDecoder.decode(this, Charsets.UTF_8)

    /** Slack escapes these three characters in the text of a command. */
    private fun String.unescape() = replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun JsonObject.alertId() = Ids.of(text("value").orEmpty(), "alert id")

    private fun JsonObject.child(
        name: String,
        key: String,
    ) = (this[name] as? JsonObject)?.text(key).orEmpty()

    private fun String.asInteraction(): JsonObject =
        try {
            JSON.parseToJsonElement(this).jsonObject
        } catch (e: IllegalArgumentException) {
            throw Invalid("The payload is not a Slack interaction")
        }

    private companion object {
        const val MAX_BODY = 1024 * 1024
        val SHUTDOWN_WAIT = 10.seconds
    }
}
