package mayday.infrastructure.credentials

import mayday.agents.ports.secondary.CredentialProvider

class StaticCredential(private val secret: String) : CredentialProvider {
    override suspend fun token() = secret
}
