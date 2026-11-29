package mayday.agents.ports.secondary

import mayday.agents.domain.model.CredentialSpec

fun interface CredentialProviderFactory {
    /** Returns a shared provider per spec, so concurrent runs reuse one token. */
    fun create(spec: CredentialSpec): CredentialProvider
}
