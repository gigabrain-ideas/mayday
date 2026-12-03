package mayday.identity.domain.secondary.inmemory

import mayday.identity.domain.model.Credential
import mayday.identity.domain.model.Delegation
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.secondary.DelegationTokens
import mayday.shared.domain.model.Ids
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import java.util.concurrent.CopyOnWriteArrayList

/** The identity provider of a component test: each exchange issues a token whose id is the delegation id. */
@TestComponent
@Primary
class RecordingDelegations : DelegationTokens {
    data class Exchange(val subject: Credential, val scopes: Set<TokenScope>, val delegation: Delegation)

    val exchanges = CopyOnWriteArrayList<Exchange>()

    override suspend fun exchange(subject: Credential, scopes: Set<TokenScope>): Delegation {
        val id = Ids.new()
        return Delegation(id, "delegated-$id", null).also { exchanges += Exchange(subject, scopes, it) }
    }

    fun delegationOf(token: String): String = exchanges.single { it.delegation.token == token }.delegation.id
}
