package mayday.agents.domain.model

import kotlinx.serialization.Serializable

/**
 * Source of the credential.
 * NONE: no auth header (for example mTLS or a network-level gateway).
 * STATIC: a fixed API key.
 * OAUTH2: a short-lived token from any OAuth 2.0 token endpoint, see [OAuthGrant] and [ClientAuth]. With an assertion
 *   file it is workload identity federation: the platform-issued token (for example a projected Kubernetes service
 *   account token) is the client assertion or the subject token.
 * FILE: a token that another process (for example a sidecar or Vault agent) writes to a file and refreshes.
 */
@Serializable
enum class CredentialMode { NONE, STATIC, OAUTH2, FILE }
