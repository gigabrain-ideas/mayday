package mayday.shared.infrastructure.credentials

import mayday.shared.infrastructure.credentials.CredentialProvider

class StaticCredential(
    private val secret: String,
) : CredentialProvider {
    override suspend fun token() = secret
}
