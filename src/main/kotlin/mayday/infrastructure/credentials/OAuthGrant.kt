package mayday.infrastructure.credentials


/**
 * OAuth 2.0 grant of [CredentialMode.OAUTH2].
 * CLIENT_CREDENTIALS (RFC 6749 4.4): client secret, or the assertion file as JWT client assertion (RFC 7523 2.2).
 * TOKEN_EXCHANGE (RFC 8693): the assertion file is the subject token; client credentials are optional.
 */
enum class OAuthGrant { CLIENT_CREDENTIALS, TOKEN_EXCHANGE }
