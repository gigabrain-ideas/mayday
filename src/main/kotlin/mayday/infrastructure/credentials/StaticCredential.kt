package mayday.infrastructure.credentials

import mayday.infrastructure.credentials.CredentialProvider

class StaticCredential(private val secret: String) : CredentialProvider {
    override suspend fun token() = secret
}
