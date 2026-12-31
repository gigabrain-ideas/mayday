package mayday.oncall.infrastructure.paging

import mayday.MaydayProperties
import mayday.shared.infrastructure.msteams.ConditionalOnMsTeams
import mayday.shared.infrastructure.msteams.MsTeamsClient
import mayday.shared.infrastructure.slack.ConditionalOnSlack
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.SlackProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Escalation pages go to MAYDAY_PAGING_WEBHOOK_URL, to Slack and to Microsoft Teams. With none of them, Mayday records the pages and sends none. */
@Configuration(proxyBeanMethods = false)
class PagingConfiguration {
    /** The buttons need the signing secret: without it Mayday cannot accept a press. */
    @Bean
    @ConditionalOnSlack
    fun slackPager(
        client: SlackClient,
        slack: SlackProperties,
        props: MaydayProperties,
    ) = SlackPager(client, props.baseUrl, buttons = slack.signingSecret.isNotBlank())

    @Bean
    @ConditionalOnMsTeams
    fun msTeamsPager(
        client: MsTeamsClient,
        props: MaydayProperties,
    ) = MsTeamsPager(client, props.baseUrl)

    @Bean
    @ConditionalOnExpression("!'\${mayday.paging.webhook-url:}'.isBlank()")
    fun webhookPager(props: MaydayProperties) =
        with(props.paging) {
            WebhookPager(
                webhookUrl.trim(),
                props.baseUrl,
                webhookSecret,
                webhookHeaders
                    .takeIf {
                        it.isNotBlank()
                    }?.let { MaydayProperties.parsePairs(it, "MAYDAY_PAGING_WEBHOOK_HEADERS") }
                    .orEmpty(),
            )
        }
}
