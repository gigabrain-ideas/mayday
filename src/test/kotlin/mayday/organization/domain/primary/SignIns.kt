package mayday.organization.domain.primary

import mayday.agents.domain.model.Agent
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.secondary.inmemory.RecordingDelegations
import org.springframework.security.oauth2.jwt.Jwt
import java.time.Instant

/** Verified access tokens as the identity provider issues them. Domain tests sign in through [Identity.signIn] with them. */
object SignIns {
    const val ISSUER = "https://idp.test"

    /** [groups] null: the token names the groups only by reference (group overage), so they are unknown. */
    fun person(
        externalId: String,
        email: String?,
        name: String? = null,
        groups: Set<String>? = null,
        emailVerified: Boolean = false,
        scopes: Set<TokenScope> = TokenScope.entries.toSet(),
        client: String? = null,
    ): Jwt =
        token(externalId, scopes, client) {
            email?.let {
                claim("email", it)
                claim("email_verified", emailVerified.toString())
            }
            name?.let { claim("name", it) }
            if (groups != null) claim("groups", groups.toList()) else claim("_claim_names", mapOf("groups" to "src1"))
        }

    private fun token(
        externalId: String,
        scopes: Set<TokenScope>,
        client: String?,
        id: String? = null,
        more: Jwt.Builder.() -> Unit = {
        },
    ): Jwt =
        Jwt
            .withTokenValue("token-${'$'}externalId")
            .header("alg", "RS256")
            .claim("iss", externalId.substringBefore('|'))
            .subject(externalId.substringAfter('|'))
            .claim("scope", scopes.joinToString(" ") { it.scope })
            .apply {
                client?.let { claim("azp", it) }
                id?.let { jti(it) }
            }.issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(300))
            .apply(more)
            .build()

    fun of(
        user: User,
        scopes: Set<TokenScope> = TokenScope.entries.toSet(),
        client: String? = null,
    ) = person(user.externalId ?: "$ISSUER|${user.id}", user.email, user.name, emailVerified = true, scopes = scopes, client = client)

    fun serviceAccount(
        clientId: String,
        scopes: Set<TokenScope> = setOf(TokenScope.READ, TokenScope.WRITE),
        email: String? = null,
    ) = token("$ISSUER|service-account-$clientId", scopes, clientId) {
        claim("client_id", clientId)
        email?.let { claim("email", it) }
    }

    fun delegated(
        user: User,
        delegationId: String,
        scopes: Set<TokenScope> = setOf(TokenScope.READ, TokenScope.WRITE),
    ) = token(user.externalId ?: "$ISSUER|${user.id}", scopes, RecordingDelegations.CLIENT, delegationId) { claim("email", user.email) }
}

/** The account of a single sign-on, created or updated like at a real sign-in. */
suspend fun Identity.upsertSso(
    externalId: String,
    email: String,
    name: String,
    groups: Set<String>? = null,
    emailVerified: Boolean = false,
): User = signIn(SignIns.person(externalId, email, name, groups, emailVerified)).user!!

suspend fun Identity.signInAs(
    user: User,
    scopes: Set<TokenScope> = TokenScope.entries.toSet(),
): Principal = signIn(SignIns.of(user, scopes))

/** The agent signs in with its own client credentials. */
suspend fun Identity.agentSignIn(agent: Agent): Principal = signIn(SignIns.serviceAccount(agent.clientId!!))

/** The agent run token of [user]: the person signed in before, so the account is linked to its identity provider subject. */
suspend fun Identity.delegatedSignIn(
    user: User,
    delegationId: String,
    scopes: Set<TokenScope> = setOf(TokenScope.READ, TokenScope.WRITE),
): Principal {
    signInAs(user)
    return signIn(SignIns.delegated(user, delegationId, scopes))
}
