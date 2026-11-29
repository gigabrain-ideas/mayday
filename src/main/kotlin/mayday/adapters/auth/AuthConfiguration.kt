package mayday.adapters.auth

import mayday.DevLoginOnSharedHost
import mayday.MaydayProperties
import mayday.audit.ports.primary.AuditTrail
import mayday.identity.ports.primary.Identity
import mayday.isLoopback
import mayday.infrastructure.tokens.TokenSigner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/** Sign-in: single sign-on, dev login on a single machine, and the session cookies. */
@Configuration(proxyBeanMethods = false)
class AuthConfiguration {
    @Bean
    fun oidc(props: MaydayProperties): OidcClient? = props.oidc.issuer.takeIf { it.isNotBlank() }?.let {
        OidcClient(OidcSettings(it, props.oidc.clientId, props.oidc.clientSecret, props.oidc.scopes,
            "${props.baseUrl}/auth/callback", MaydayProperties.csv(props.oidc.audiences).toSet(), props.oidc.groupsClaim))
    }

    @Bean
    fun sessions(props: MaydayProperties, signer: TokenSigner) =
        Sessions(signer, Duration.ofHours(props.sessionHours), props.baseUrl.startsWith("https"))

    @Bean
    fun authenticator(props: MaydayProperties, identity: Identity, audit: AuditTrail, oidc: OidcClient?, sessions: Sessions) =
        Authenticator(identity, oidc, sessions, props.devLogin.also { if (it && !isLoopback(props.baseUrl)) throw DevLoginOnSharedHost(props.baseUrl) },
            props.baseUrl, audit)
}
