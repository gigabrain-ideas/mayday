package mayday.shared.domain.model

import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Time-ordered uuid identifiers (version 7) and random secrets. */
object Ids {
    private val random = SecureRandom()
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    fun new(): UUID {
        val msb = (System.currentTimeMillis() shl 16) or 0x7000L or (random.nextLong() and 0x0FFFL)
        val lsb = (random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE
        return UUID(msb, lsb)
    }

    /** The id in [text]. [what] names the id in the error, for example "team id". */
    fun of(
        text: String,
        what: String = "id",
    ): UUID =
        try {
            UUID.fromString(text)
        } catch (_: IllegalArgumentException) {
            throw Invalid("'$text' is not a valid $what. An id is a UUID, for example 0190f1e2-7a3b-7c4d-8e5f-0a1b2c3d4e5f.")
        }

    /** Like [of], but a blank [text] is no id. */
    fun ofOrNull(
        text: String?,
        what: String = "id",
    ): UUID? = text?.takeIf { it.isNotBlank() }?.let { of(it, what) }

    fun of(
        texts: List<String>,
        what: String = "id",
    ): List<UUID> = texts.map { of(it, what) }

    fun secret(bytes: Int = 32): String = b64.encodeToString(ByteArray(bytes).also(random::nextBytes))
}
