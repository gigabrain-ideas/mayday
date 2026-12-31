package mayday.chat.application.msteams

import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.jwk.source.RateLimitReachedException
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jose.util.DefaultResourceRetriever
import com.nimbusds.jose.util.Resource
import com.nimbusds.jose.util.ResourceRetriever
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mayday.shared.application.security.unauthenticatedEntryPoint
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.msteams.ConditionalOnMsTeams
import mayday.shared.infrastructure.msteams.MsTeamsProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.JwtAudienceValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.web.SecurityFilterChain
import java.net.URI
import java.time.Duration

/** Teams sends no Keycloak token but a token of the Bot Connector service of Microsoft, so its address has its own filter chain. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnMsTeams
class MsTeamsSecurity {
    @Bean
    @Order(0)
    fun msTeamsFilterChain(
        http: HttpSecurity,
        teams: MsTeamsProperties,
    ): SecurityFilterChain {
        http {
            securityMatcher("/msteams/**")
            csrf { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests { authorize(anyRequest, authenticated) }
            oauth2ResourceServer {
                jwt { jwtDecoder = decoder(teams) }
                authenticationEntryPoint = unauthenticatedEntryPoint()
            }
            exceptionHandling { authenticationEntryPoint = unauthenticatedEntryPoint() }
        }
        return http.build()
    }

    /** The checks that Microsoft asks for: signature, issuer, the own bot as audience, and 5 minutes of clock difference. */
    private fun decoder(teams: MsTeamsProperties): JwtDecoder {
        val download = DefaultResourceRetriever(TIMEOUT_MILLIS, TIMEOUT_MILLIS)
        val endorsed = ResourceRetriever { url -> download.retrieveResource(url).run { Resource(teamsKeys(content), contentType) } }
        val keys = JWKSourceBuilder.create<SecurityContext>(URI(teams.keysUrl.trim()).toURL(), endorsed).build()
        val decoder =
            NimbusJwtDecoder.withJwkSource(keys).build().apply {
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        JwtTimestampValidator(Duration.ofMinutes(5)),
                        JwtIssuerValidator("https://api.botframework.com"),
                        JwtAudienceValidator(teams.appId.trim()),
                    ),
                )
            }
        // Mayday asks Microsoft for new keys only from time to time. Until then, a token with an unknown key is not valid.
        return JwtDecoder { token ->
            try {
                decoder.decode(token)
            } catch (e: JwtException) {
                val unknownKey = generateSequence<Throwable>(e) { it.cause }.any { it is RateLimitReachedException }
                throw if (unknownKey) BadJwtException("Unknown key", e) else e
            }
        }
    }

    /** Microsoft names the chat products that each key can sign for. Only the keys for Teams count here. */
    private fun teamsKeys(keySet: String): String {
        val keys = JSON.parseToJsonElement(keySet).jsonObject["keys"] as? JsonArray
        val teams = keys.orEmpty().filter { JsonPrimitive("msteams") in (it.jsonObject["endorsements"] as? JsonArray).orEmpty() }
        return JsonObject(mapOf("keys" to JsonArray(teams))).toString()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5000
    }
}
