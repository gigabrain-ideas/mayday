package mayday.chat.application.msteams

import jakarta.servlet.http.HttpServletRequest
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
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import mayday.shared.infrastructure.chat.ACKNOWLEDGE
import mayday.shared.infrastructure.chat.ChatButton
import mayday.shared.infrastructure.chat.RESOLVE
import mayday.shared.infrastructure.chat.TITLE_LENGTH
import mayday.shared.infrastructure.chat.resolveButton
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.child
import mayday.shared.infrastructure.json.text
import mayday.shared.infrastructure.msteams.ConditionalOnMsTeams
import mayday.shared.infrastructure.msteams.MsTeamsChat
import mayday.shared.infrastructure.msteams.MsTeamsClient
import mayday.shared.infrastructure.msteams.msTeamsMessage
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.HtmlUtils

/**
 * The messages that people write to the bot, and the buttons of its cards. [MsTeamsSecurity] checked that Microsoft sent the request; the
 * person who wrote is the caller of the use case. Teams waits some seconds for the HTTP answer; the result comes later as a message.
 */
@RestController
@ConditionalOnMsTeams
class MsTeamsEndpoints(
    private val teams: MsTeamsClient,
    private val identity: Identity,
    private val commands: ChatCommands,
    private val alerts: Alerts,
    private val work: ChatWork,
    private val props: MaydayProperties,
) {
    @PostMapping("/msteams/messages", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun receive(
        request: HttpServletRequest,
        @AuthenticationPrincipal token: Jwt,
    ): String {
        val activity = request.chatBody().asActivity()
        // The answers carry the token of the bot, so they go only to the address that Microsoft signed.
        val signedUrl =
            token.claims.entries
                .firstOrNull { it.key.equals("serviceurl", ignoreCase = true) }
                ?.value
        val serviceUrl = activity.text("serviceUrl")
        if (serviceUrl == null || serviceUrl != signedUrl || activity.text("channelId") != "msteams") {
            throw Unauthenticated("The request is not from Microsoft Teams")
        }
        val chat = MsTeamsChat(serviceUrl, activity.child("conversation").text("id").orEmpty())
        return when (activity.text("type")) {
            "message" -> {
                command(request, activity, chat)
                NOTHING
            }

            "invoke" -> {
                press(request, activity, chat)
            }

            else -> {
                NOTHING
            }
        }
    }

    private fun command(
        request: HttpServletRequest,
        activity: JsonObject,
        chat: MsTeamsChat,
    ) = work.run(
        request,
        principal = { activity.sender() },
        act = { commands.run(activity.text("text").orEmpty().unescape()) },
        show = { teams.send(chat, it.message()) },
        refuse = { teams.send(chat, msTeamsMessage(it, listOf(it))) },
    )

    /** A button of a page. The message then shows the state of the alert, or the reason comes as a new message. */
    private fun press(
        request: HttpServletRequest,
        activity: JsonObject,
        chat: MsTeamsChat,
    ): String {
        val action = activity.child("value").child("action")
        val press: suspend () -> Alert =
            when (action.text("verb")) {
                ACKNOWLEDGE -> suspend { alerts.acknowledge(action.alertId()) }
                RESOLVE -> suspend { alerts.resolve(action.alertId()) }
                else -> return NOTHING
            }
        work.run(
            request,
            principal = { activity.sender() },
            act = press,
            show = { alert ->
                val buttons = if (alert.status == AlertStatus.RESOLVED) emptyList() else listOf(resolveButton(alert.id))
                teams.update(chat, activity.text("replyToId").orEmpty(), alert.answer().message(buttons))
            },
            refuse = { teams.send(chat, msTeamsMessage(it, listOf(it))) },
        )
        return ACCEPTED
    }

    /** The Mayday account of the person who wrote, by the email in the Microsoft Entra tenant of the organization. */
    private suspend fun JsonObject.sender(): Principal {
        val id = child("from").text("aadObjectId") ?: throw Forbidden(STRANGER)
        val member = teams.member(Ids.of(id, "Microsoft Entra object id")) ?: throw Forbidden(STRANGER)
        return identity.principalForChat(member.email)
    }

    private fun ChatAnswer.message(buttons: List<ChatButton> = emptyList()): JsonObject {
        val lines = text.lines() + listOfNotNull(link?.label?.take(TITLE_LENGTH))
        return msTeamsMessage(lines.joinToString(" "), lines, link?.let { props.baseUrl + it.path }, buttons)
    }

    /** Teams can send characters as HTML entities, and spaces from a copied text as no-break spaces. */
    private fun String.unescape() = HtmlUtils.htmlUnescape(this).replace('\u00a0', ' ')

    private fun JsonObject.alertId() = Ids.of(child("data").text("value").orEmpty(), "alert id")

    private fun ByteArray.asActivity(): JsonObject =
        try {
            JSON.parseToJsonElement(decodeToString()).jsonObject
        } catch (e: IllegalArgumentException) {
            throw Invalid("The request is not a Teams activity")
        }

    private companion object {
        const val STRANGER = "Mayday accepts only members of its own Microsoft Entra organization."
        const val NOTHING = "{}"

        /** Teams shows the text for a moment, until the message changes. */
        const val ACCEPTED = """{"statusCode":200,"type":"application/vnd.microsoft.activity.message","value":"Mayday is on it."}"""
    }
}
