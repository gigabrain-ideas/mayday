package mayday.chat.application.slack

import mayday.organization.domain.primary.Identity
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.SlackProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** Commands and buttons need the bot token (who is the member?) and the signing secret (is it Slack?). */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ConditionalOnExpression("!'\${mayday.slack.bot-token:}'.isBlank() and !'\${mayday.slack.signing-secret:}'.isBlank()")
annotation class ConditionalOnSlackCommands

@Configuration(proxyBeanMethods = false)
@ConditionalOnSlackCommands
class SlackEndpointsConfiguration {
    @Bean
    fun slackSignature(
        slack: SlackProperties,
        clock: Clock,
    ) = SlackSignature(slack.signingSecret.trim(), clock)

    @Bean
    fun slackMembers(
        slack: SlackClient,
        identity: Identity,
    ) = SlackMembers(slack, identity)
}
