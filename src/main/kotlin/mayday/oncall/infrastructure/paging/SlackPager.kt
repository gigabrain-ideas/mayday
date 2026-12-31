package mayday.oncall.infrastructure.paging

import com.github.benmanes.caffeine.cache.Caffeine
import kotlinx.serialization.json.jsonObject
import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.model.PageRecipient
import mayday.oncall.domain.secondary.Pager
import mayday.oncall.domain.secondary.sendToEach
import mayday.shared.infrastructure.slack.ACKNOWLEDGE
import mayday.shared.infrastructure.slack.RESOLVE
import mayday.shared.infrastructure.slack.SlackButton
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.slackBlocks
import mayday.shared.infrastructure.slack.slackEscape
import mayday.shared.infrastructure.slack.slackLink
import mayday.shared.infrastructure.slack.text
import java.time.Duration

/**
 * Sends each person of a page a direct message with the buttons of [buttons]. Slack finds the person by the email of the Mayday account.
 * The page fails when one person did not get it; the others still do.
 */
class SlackPager(
    private val slack: SlackClient,
    private val publicUrl: String,
    private val buttons: Boolean,
) : Pager {
    /** Slack allows about 50 lookups in a minute, and an outage pages the same people again and again. */
    private val members =
        Caffeine
            .newBuilder()
            .expireAfterWrite(Duration.ofHours(1))
            .maximumSize(10_000)
            .build<String, String>()

    override suspend fun page(notice: PageNotice) {
        val title = notice.alertTitle.take(TITLE)
        val markdown =
            "*${notice.severity}* ${slackLink("$publicUrl/alerts/${notice.alertId}", title)}\n" +
                "Level ${notice.level} of ${slackEscape(notice.policyName)}"
        val id = notice.alertId.toString()
        val actions =
            if (buttons) {
                listOf(SlackButton("Acknowledge", ACKNOWLEDGE, id, primary = true), SlackButton("Resolve", RESOLVE, id))
            } else {
                emptyList()
            }
        val blocks = slackBlocks(markdown, actions).toString()
        sendToEach(notice.recipients) { send(it, "${notice.severity} ${slackEscape(title)}", blocks) }
    }

    private suspend fun send(
        person: PageRecipient,
        text: String,
        blocks: String,
    ) {
        val member = members.getIfPresent(person.email) ?: lookUp(person.email)
        slack.call("chat.postMessage", "channel" to member, "text" to text, "blocks" to blocks, "unfurl_links" to "false")
    }

    private suspend fun lookUp(email: String): String {
        val user = slack.call("users.lookupByEmail", "email" to email)["user"]!!.jsonObject
        return user.text("id")!!.also { members.put(email, it) }
    }

    private companion object {
        const val TITLE = 200
    }
}
