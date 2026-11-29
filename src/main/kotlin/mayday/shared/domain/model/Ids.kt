package mayday.shared.domain.model

import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

/** Time-ordered 128-bit identifiers (48-bit millisecond prefix) and random secrets. */
object Ids {
    private val random = SecureRandom()
    private val hex = HexFormat.of()
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    fun new(): String {
        val bytes = ByteArray(16).also(random::nextBytes)
        val ts = System.currentTimeMillis()
        for (i in 0 until 6) bytes[i] = (ts shr (40 - 8 * i)).toByte()
        return hex.formatHex(bytes)
    }

    fun secret(bytes: Int = 32): String = b64.encodeToString(ByteArray(bytes).also(random::nextBytes))
}
