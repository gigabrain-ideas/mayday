package mayday.shared.infrastructure.msteams

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The bot of the Teams app: a single-tenant app registration in the Microsoft Entra tenant of the organization. */
@ConfigurationProperties("mayday.msteams")
data class MsTeamsProperties(
    val appId: String = "",
    val clientSecret: String = "",
    val tenantId: String = "",
    /** Where Mayday starts a chat. Teams sends the address for answers with each request. */
    val serviceUrl: String,
    val graphUrl: String,
    val loginUrl: String,
    /** The keys that sign the requests of Teams. */
    val keysUrl: String,
)

/** Teams is on when MAYDAY_MSTEAMS_APP_ID is set. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@ConditionalOnExpression("!'\${mayday.msteams.app-id:}'.isBlank()")
annotation class ConditionalOnMsTeams

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MsTeamsProperties::class)
class MsTeamsConfiguration {
    @Bean
    @ConditionalOnMsTeams
    fun msTeamsClient(teams: MsTeamsProperties): MsTeamsClient {
        require(teams.clientSecret.isNotBlank()) { "MAYDAY_MSTEAMS_CLIENT_SECRET is required with MAYDAY_MSTEAMS_APP_ID" }
        require(teams.tenantId.isNotBlank()) { "MAYDAY_MSTEAMS_TENANT_ID is required with MAYDAY_MSTEAMS_APP_ID" }
        return MsTeamsClient(teams, MicrosoftTokens(teams))
    }
}
