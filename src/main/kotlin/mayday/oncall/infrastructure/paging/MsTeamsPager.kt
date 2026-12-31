package mayday.oncall.infrastructure.paging

import com.github.benmanes.caffeine.cache.Caffeine
import kotlinx.serialization.json.JsonObject
import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.secondary.Pager
import mayday.oncall.domain.secondary.sendToEach
import mayday.shared.infrastructure.chat.TITLE_LENGTH
import mayday.shared.infrastructure.chat.acknowledgeButton
import mayday.shared.infrastructure.chat.resolveButton
import mayday.shared.infrastructure.msteams.MsTeamsChat
import mayday.shared.infrastructure.msteams.MsTeamsClient
import mayday.shared.infrastructure.msteams.MsTeamsException
import mayday.shared.infrastructure.msteams.msTeamsMessage
import java.time.Duration

/**
 * Sends each person of a page a message with buttons in their personal chat with the bot. Microsoft Entra finds the person by the email of
 * the Mayday account. The page fails when one person did not get it; the others still do.
 */
class MsTeamsPager(
    private val teams: MsTeamsClient,
    private val publicUrl: String,
) : Pager {
    /** An outage pages the same people again and again, and Teams limits how often a bot asks for a chat. */
    private val chats =
        Caffeine
            .newBuilder()
            .expireAfterWrite(Duration.ofHours(1))
            .maximumSize(10_000)
            .build<String, MsTeamsChat>()

    override suspend fun page(notice: PageNotice) {
        val title = "${notice.severity} ${notice.alertTitle.take(TITLE_LENGTH)}"
        val message =
            msTeamsMessage(
                title,
                listOf(title, "Level ${notice.level} of ${notice.policyName}"),
                "$publicUrl/alerts/${notice.alertId}",
                listOf(acknowledgeButton(notice.alertId), resolveButton(notice.alertId)),
            )
        sendToEach(notice.recipients) { send(it.email, message) }
    }

    private suspend fun send(
        email: String,
        message: JsonObject,
    ) = teams.send(chats.getIfPresent(email) ?: openChat(email), message)

    private suspend fun openChat(email: String): MsTeamsChat {
        val person = teams.member(email) ?: throw MsTeamsException("users", "user_not_found")
        return teams.chatWith(person.id).also { chats.put(email, it) }
    }
}
