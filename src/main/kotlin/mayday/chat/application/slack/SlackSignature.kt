package mayday.chat.application.slack

import mayday.shared.domain.services.Crypto
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** Slack signs each request with the signing secret of the app: HMAC-SHA256 over `v0:<timestamp>:<raw body>`. */
class SlackSignature(
    secret: String,
    private val clock: Clock,
) {
    private val key = secret.toByteArray()

    /** False for a wrong signature, and for a request that is more than 5 minutes old or early: a copy of it cannot come later. */
    fun valid(
        timestamp: String?,
        signature: String?,
        body: ByteArray,
    ): Boolean {
        val seconds = timestamp?.toLongOrNull() ?: return false
        if (signature == null || key.isEmpty()) return false
        if (Duration.ofSeconds(Math.abs(clock.instant().epochSecond - seconds)) > WINDOW) return false
        val expected = "v0=" + Crypto.hex(Crypto.hmac(key, "v0:$timestamp:".toByteArray() + body))
        return Crypto.equal(expected.toByteArray(), signature.toByteArray())
    }

    private companion object {
        val WINDOW: Duration = Duration.ofMinutes(5)
    }
}
