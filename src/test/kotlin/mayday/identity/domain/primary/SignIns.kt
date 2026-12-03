package mayday.identity.domain.primary

import mayday.agents.domain.model.Agent
import mayday.identity.domain.model.Credential
import mayday.identity.domain.model.IdentityClaims
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.model.User
import mayday.identity.domain.primary.Identity

/** Claims as the identity provider adapter reads them from a verified access token. Domain tests sign in through [Identity.signIn] with them. */
object SignIns {
    const val ISSUER = "https://idp.test"

    fun person(
        externalId: String,
        email: String?,
        name: String? = null,
        groups: Set<String>? = null,
        emailVerified: Boolean = false,
        scopes: Set<TokenScope> = TokenScope.entries.toSet(),
        client: String? = null,
    ) = IdentityClaims(externalId, email, emailVerified, name, groups, scopes, client, false, null, Credential("token-of-$externalId"))

    fun of(user: User, scopes: Set<TokenScope> = TokenScope.entries.toSet(), client: String? = null) =
        person(user.externalId ?: "$ISSUER|${user.id}", user.email, user.name, emailVerified = true, scopes = scopes, client = client)

    fun serviceAccount(clientId: String, scopes: Set<TokenScope> = setOf(TokenScope.READ, TokenScope.WRITE)) =
        IdentityClaims("$ISSUER|service-account-$clientId", null, false, null, null, scopes, clientId, true, null, null)

    fun delegated(user: User, delegationId: String, scopes: Set<TokenScope> = setOf(TokenScope.READ, TokenScope.WRITE)) =
        of(user, scopes).copy(delegationId = delegationId, credential = null)
}

/** The account of a single sign-on, created or updated like at a real sign-in. */
suspend fun Identity.upsertSso(externalId: String, email: String, name: String, groups: Set<String>? = null, emailVerified: Boolean = false): User =
    signIn(SignIns.person(externalId, email, name, groups, emailVerified)).user!!

suspend fun Identity.signInAs(user: User, scopes: Set<TokenScope> = TokenScope.entries.toSet()): Principal = signIn(SignIns.of(user, scopes))

/** The agent signs in with its own client credentials. */
suspend fun Identity.agentSignIn(agent: Agent): Principal = signIn(SignIns.serviceAccount(agent.clientId!!))

/** The agent run token of [user]: the person signed in before, so the account is linked to its identity provider subject. */
suspend fun Identity.delegatedSignIn(user: User, delegationId: String, scopes: Set<TokenScope> = setOf(TokenScope.READ, TokenScope.WRITE)): Principal {
    signInAs(user)
    return signIn(SignIns.delegated(user, delegationId, scopes))
}
