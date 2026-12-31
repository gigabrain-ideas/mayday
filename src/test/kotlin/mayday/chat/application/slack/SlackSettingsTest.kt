package mayday.chat.application.slack

import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.SlackConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which parts of Slack an installation turns on. */
class SlackSettingsTest {
    private val mayday =
        ApplicationContextRunner()
            .withUserConfiguration(SlackConfiguration::class.java, SlackEndpointsConfiguration::class.java, SlackEndpoints::class.java)
            .withPropertyValues("mayday.slack.api-url=https://slack.example.com/api/")

    private fun parts(vararg settings: String): List<Int> {
        var parts = emptyList<Int>()
        mayday.withPropertyValues(*settings).run { context ->
            parts = listOf(SlackClient::class.java, SlackEndpoints::class.java).map { context.getBeanNamesForType(it).size }
        }
        return parts
    }

    @Test
    fun `with only the bot token Mayday sends pages and has no address for commands and buttons`() =
        assertEquals(listOf(1, 0), parts("mayday.slack.bot-token=xoxb-1", "mayday.slack.signing-secret= "))

    @Test
    fun `with no bot token Slack is off`() = assertEquals(listOf(0, 0), parts("mayday.slack.signing-secret=secret"))
}
