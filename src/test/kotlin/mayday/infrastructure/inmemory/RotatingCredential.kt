package mayday.infrastructure.inmemory

import mayday.infrastructure.credentials.CredentialProvider

/** A rotating short-lived token: each invalidate issues the next generation. */
class RotatingCredential : CredentialProvider {
    @Volatile var generation = 1
    @Volatile var invalidations = 0
    override suspend fun token() = "token-gen-$generation"
    override fun invalidate() {
        invalidations++
        generation++
    }
}
