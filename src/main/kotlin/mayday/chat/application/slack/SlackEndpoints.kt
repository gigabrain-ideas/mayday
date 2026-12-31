package mayday.chat.application.slack

import jakarta.servlet.http.HttpServletRequest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mayday.MaydayProperties
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.Alerts
import mayday.audit.domain.model.AuditContext
import mayday.chat.domain.model.ChatAnswer
import mayday.chat.domain.services.ChatCommands
import mayday.chat.domain.services.answer
import mayday.organization.domain.services.CallerToken
import mayday.organization.domain.services.asCaller
import mayday.shared.application.http.AuditFilter
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Ids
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
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.net.URLDecoder
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The slash command and the buttons of the Slack app. Slack sends no access token: its signature proves the sender, and the Slack member
 * is the caller of the use case. Slack waits 3 seconds for the answer.
 */
@RestController
@ConditionalOnSlackCommands
class SlackEndpoints(
    private val signature: SlackSignature,
    private val members: SlackMembers,
    private val commands: ChatCommands,
    private val alerts: Alerts,
    private val slack: SlackClient,
    private val props: MaydayProperties,
) {
    private val log = Logger.getLogger("mayday.slack")

    @PostMapping("/slack/commands")
    suspend fun command(request: HttpServletRequest): ResponseEntity<String> {
        val form = request.signedForm()
        val answer =
            try {
                asMember(request, form["user_id"].orEmpty()) { commands.run(form["text"].orEmpty().unescape()) }.markdown()
            } catch (e: DomainException) {
                request.setAttribute(AuditFilter.REASON, e.code)
                slackEscape(e.message.orEmpty())
            } catch (e: SlackException) {
                log.log(Level.WARNING, "Slack did not tell who sent the command", e)
                request.setAttribute(AuditFilter.REASON, "unavailable")
                "Slack did not answer Mayday. Nothing changed. Try again."
            }
        val body =
            buildJsonObject {
                put("response_type", "ephemeral")
                put("text", answer)
            }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(JSON.encodeToString(JsonElement.serializer(), body))
    }

    /** A button of a page. The message then shows the state of the alert, or the reason in its thread. */
    @PostMapping("/slack/interactions")
    suspend fun interaction(request: HttpServletRequest): ResponseEntity<String> {
        val payload = JSON.parseToJsonElement(request.signedForm()["payload"].orEmpty()).jsonObject
        val action = payload["actions"]?.jsonArray?.firstOrNull()?.jsonObject
        val press: suspend () -> Alert =
            when (action?.text("action_id")) {
                ACKNOWLEDGE -> suspend { alerts.acknowledge(action.alertId()) }
                RESOLVE -> suspend { alerts.resolve(action.alertId()) }
                else -> return ResponseEntity.ok().build()
            }
        val message = arrayOf("channel" to payload.child("channel", "id"), "ts" to payload.child("message", "ts"))
        try {
            val alert = asMember(request, payload.child("user", "id"), press)
            val text = alert.answer().markdown()
            val buttons =
                if (alert.status == AlertStatus.RESOLVED) emptyList() else listOf(SlackButton("Resolve", RESOLVE, alert.id.toString()))
            tell("chat.update", *message, "text" to text, "blocks" to slackBlocks(text, buttons).toString())
        } catch (e: DomainException) {
            request.setAttribute(AuditFilter.REASON, e.code)
            tell("chat.postMessage", message[0], "thread_ts" to message[1].second, "text" to slackEscape(e.message.orEmpty()))
        }
        return ResponseEntity.ok().build()
    }

    private suspend fun <T> asMember(
        request: HttpServletRequest,
        slackUserId: String,
        block: suspend () -> T,
    ): T {
        val token = CallerToken(members.principal(slackUserId), "slack")
        (request.getAttribute(AuditFilter.CONTEXT) as? AuditContext)?.caller = token.audit()
        return asCaller(token, block)
    }

    /** The work is done and saved. A message that Slack does not take must not look like a failure of it. */
    private suspend fun tell(
        method: String,
        vararg args: Pair<String, String>,
    ) {
        try {
            slack.call(method, *args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.log(Level.WARNING, "The Slack message was not changed", e)
        }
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
    ) = this[name]?.jsonObject?.text(key).orEmpty()

    private companion object {
        const val MAX_BODY = 1024 * 1024
    }
}
