package mayday.organization.domain.secondary.inmemory

import mayday.Resettable
import mayday.organization.domain.model.Delegation
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.secondary.DelegationTokens
import mayday.shared.domain.model.Ids
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import org.springframework.security.oauth2.jwt.Jwt
import java.util.concurrent.CopyOnWriteArrayList

/** The identity provider of a component test: each exchange issues a token whose id is the delegation id. */
@TestComponent
@Primary
class RecordingDelegations :
    DelegationTokens,
    Resettable {
    data class Exchange(
        val scopes: Set<TokenScope>,
        val delegation: Delegation,
    )

    val exchanges = CopyOnWriteArrayList<Exchange>()

    override fun reset() = exchanges.clear()

    override suspend fun exchange(scopes: Set<TokenScope>): Delegation {
        val id = Ids.new()
        return Delegation(id.toString(), "delegated-$id", null).also { exchanges += Exchange(scopes, it) }
    }

    override fun issued(jwt: Jwt): Boolean = jwt.getClaimAsString("azp") == CLIENT

    fun delegationOf(token: String): String = exchanges.single { it.delegation.token == token }.delegation.id

    companion object {
        /** The client of Mayday that exchanges tokens. */
        const val CLIENT = "mayday-exchange"
    }
}
