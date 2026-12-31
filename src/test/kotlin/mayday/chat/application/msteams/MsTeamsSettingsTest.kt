package mayday.chat.application.msteams

import mayday.shared.infrastructure.msteams.MsTeamsClient
import mayday.shared.infrastructure.msteams.MsTeamsConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** What an installation must set before Teams is on. */
class MsTeamsSettingsTest {
    private val mayday =
        ApplicationContextRunner()
            .withUserConfiguration(MsTeamsConfiguration::class.java)
            .withPropertyValues(
                "mayday.msteams.service-url=https://teams.example.com",
                "mayday.msteams.graph-url=https://graph.example.com",
                "mayday.msteams.login-url=https://login.example.com",
                "mayday.msteams.keys-url=https://login.example.com/keys",
            )

    private fun startError(vararg settings: String): String {
        var error = ""
        mayday.withPropertyValues(*settings).run { context ->
            error = generateSequence(context.startupFailure) { it.cause }.last().message.orEmpty()
        }
        return error
    }

    @Test
    fun `with no app id Teams is off`() {
        mayday.withPropertyValues("mayday.msteams.app-id= ", "mayday.msteams.client-secret=secret").run { context ->
            assertEquals(0, context.getBeanNamesForType(MsTeamsClient::class.java).size)
        }
    }

    @Test
    fun `with a part of the settings Mayday does not start and names what is missing`() {
        assertContains(startError("mayday.msteams.app-id=1", "mayday.msteams.tenant-id=2"), "MAYDAY_MSTEAMS_CLIENT_SECRET")
        assertContains(startError("mayday.msteams.app-id=1", "mayday.msteams.client-secret=2"), "MAYDAY_MSTEAMS_TENANT_ID")
    }
}
