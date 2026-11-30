package mayday.infrastructure.credentials

import mayday.infrastructure.credentials.CredentialSpec

fun interface CredentialProviderFactory {
    /** Returns a shared provider per spec, so concurrent runs reuse one token. */
    fun create(spec: CredentialSpec): CredentialProvider
}
