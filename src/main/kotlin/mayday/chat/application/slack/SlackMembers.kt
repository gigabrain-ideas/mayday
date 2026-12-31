package mayday.chat.application.slack

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.shared.domain.model.Forbidden
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.flag
import mayday.shared.infrastructure.slack.text

/**
 * The Mayday account of a Slack member, by the email that Slack confirmed. Only members of the workspace of the app count: in a shared
 * channel, people of other organizations can press buttons too, and their organization decides which email they have.
 */
class SlackMembers(
    private val slack: SlackClient,
    private val identity: Identity,
) {
    @Volatile private var workspace: String? = null

    suspend fun principal(slackUserId: String): Principal {
        val user = slack.call("users.info", "user" to slackUserId)["user"]!!.jsonObject
        val email = (user["profile"] as? JsonObject)?.text("email")
        val member = user.text("team_id") == workspace() && !user.flag("deleted")
        if (!member || email == null || !user.flag("is_email_confirmed")) {
            throw Forbidden("Mayday accepts only members of its own Slack workspace with a confirmed email.")
        }
        return identity.principalForChat(email)
    }

    private suspend fun workspace(): String = workspace ?: slack.call("auth.test").text("team_id")!!.also { workspace = it }
}
