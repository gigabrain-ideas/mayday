package mayday.shared.infrastructure.credentials

/** Supplies the credential for one call. Implementations cache short-lived tokens and refresh them before they expire. */
interface CredentialProvider {
    suspend fun token(): String

    /** Drops the cached token, for example after the gateway answered HTTP 401. */
    fun invalidate() = Unit
}
