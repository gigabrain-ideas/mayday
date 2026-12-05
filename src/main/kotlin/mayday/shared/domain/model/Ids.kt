package mayday.shared.domain.model

import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Time-ordered uuid identifiers (version 7) and random secrets. */
object Ids {
    private val random = SecureRandom()
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    fun new(): String {
        val msb = (System.currentTimeMillis() shl 16) or 0x7000L or (random.nextLong() and 0x0FFFL)
        val lsb = (random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE
        return UUID(msb, lsb).toString()
    }

    fun secret(bytes: Int = 32): String = b64.encodeToString(ByteArray(bytes).also(random::nextBytes))
}
