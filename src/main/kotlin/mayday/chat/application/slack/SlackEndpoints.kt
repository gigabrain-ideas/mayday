package mayday.chat.application.slack

import jakarta.servlet.http.HttpServletRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mayday.MaydayProperties
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.Alerts
import mayday.chat.application.ChatWork
import mayday.chat.application.chatBody
import mayday.chat.domain.model.ChatAnswer
import mayday.chat.domain.services.ChatCommands
import mayday.chat.domain.services.answer
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import mayday.shared.infrastructure.chat.ACKNOWLEDGE
import mayday.shared.infrastructure.chat.RESOLVE
import mayday.shared.infrastructure.chat.resolveButton
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.child
import mayday.shared.infrastructure.json.text
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.slackBlocks
import mayday.shared.infrastructure.slack.slackEscape
import mayday.shared.infrastructure.slack.slackLink
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URLDecoder

/**
 * The slash command and the buttons of the Slack app. Slack sends no access token: its signature proves the sender, and the Slack member
 * is the caller of the use case. Slack waits 3 seconds for the HTTP answer; the result comes later as a message.
 */
@RestController
@ConditionalOnSlackCommands
class SlackEndpoints(
    private val signature: SlackSignature,
    private val members: SlackMembers,
    private val commands: ChatCommands,
    private val alerts: Alerts,
    private val slack: SlackClient,
    private val work: ChatWork,
    private val props: MaydayProperties,
) {
    @PostMapping("/slack/commands")
    fun command(request: HttpServletRequest) {
        val form = request.signedForm()

        suspend fun say(text: String) = slack.respond(form["response_url"].orEmpty(), text)
        work.run(
            request,
            principal = { members.principal(form["user_id"].orEmpty()) },
            act = { commands.run(form["text"].orEmpty().unescape()) },
            show = { say(it.markdown()) },
            refuse = { say(slackEscape(it)) },
        )
    }

    /** A button of a page. The message then shows the state of the alert, or the reason in its thread. */
    @PostMapping("/slack/interactions")
    fun interaction(request: HttpServletRequest) {
        val payload = request.signedForm()["payload"].orEmpty().asInteraction()
        val action = (payload["actions"] as? JsonArray)?.firstOrNull() as? JsonObject
        val press: suspend () -> Alert =
            when (action?.text("action_id")) {
                ACKNOWLEDGE -> suspend { alerts.acknowledge(action.alertId()) }
                RESOLVE -> suspend { alerts.resolve(action.alertId()) }
                else -> return
            }
        val channel = "channel" to payload.child("channel").text("id").orEmpty()
        val message = payload.child("message").text("ts").orEmpty()
        work.run(
            request,
            principal = { members.principal(payload.child("user").text("id").orEmpty()) },
            act = press,
            show = { alert ->
                val text = alert.answer().markdown()
                val buttons = if (alert.status == AlertStatus.RESOLVED) emptyList() else listOf(resolveButton(alert.id))
                slack.call("chat.update", channel, "ts" to message, "text" to text, "blocks" to slackBlocks(text, buttons).toString())
            },
            refuse = { slack.call("chat.postMessage", channel, "thread_ts" to message, "text" to slackEscape(it)) },
        )
    }

    private fun ChatAnswer.markdown() = slackEscape(text) + link?.let { " " + slackLink(props.baseUrl + it.path, it.label) }.orEmpty()

    /** The signature covers the bytes as Slack sent them, so they are read before anything parses them. */
    private fun HttpServletRequest.signedForm(): Map<String, String> {
        val body = chatBody()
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

    private fun String.asInteraction(): JsonObject =
        try {
            JSON.parseToJsonElement(this).jsonObject
        } catch (e: IllegalArgumentException) {
            throw Invalid("The payload is not a Slack interaction")
        }
}
