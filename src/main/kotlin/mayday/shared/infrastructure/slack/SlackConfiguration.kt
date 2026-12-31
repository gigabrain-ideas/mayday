package mayday.shared.infrastructure.slack

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** [botToken] sends pages. [signingSecret] proves that commands and buttons come from Slack; without it Mayday accepts none. */
@ConfigurationProperties("mayday.slack")
data class SlackProperties(
    val botToken: String = "",
    val signingSecret: String = "",
    val apiUrl: String,
)

/** Slack is on when MAYDAY_SLACK_BOT_TOKEN is set. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@ConditionalOnExpression("!'\${mayday.slack.bot-token:}'.isBlank()")
annotation class ConditionalOnSlack

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SlackProperties::class)
class SlackConfiguration {
    @Bean
    @ConditionalOnSlack
    fun slackClient(slack: SlackProperties) = SlackClient(slack.apiUrl.trim().trimEnd('/') + "/", slack.botToken.trim())
}
