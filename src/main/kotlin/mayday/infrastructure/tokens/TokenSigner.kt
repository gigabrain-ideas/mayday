package mayday.infrastructure.tokens

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mayday.infrastructure.json.JSON
import mayday.shared.domain.logic.Crypto

/** Compact HS256 JWS so that agents can read the claims with any JWT library. */
class TokenSigner(private val key: ByteArray) {
    private val header = Crypto.b64("""{"alg":"HS256","typ":"JWT"}""".toByteArray())

    fun sign(claims: JsonObject): String {
        val body = Crypto.b64(JSON.encodeToString(JsonObject.serializer(), claims).toByteArray())
        val sig = Crypto.b64(Crypto.hmac(key, "$header.$body".toByteArray()))
        return "$header.$body.$sig"
    }

    fun verify(token: String): JsonObject? {
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != header) return null
        val expected = Crypto.hmac(key, "${parts[0]}.${parts[1]}".toByteArray())
        val actual = runCatching { Crypto.unb64(parts[2]) }.getOrNull() ?: return null
        if (!Crypto.equal(expected, actual)) return null
        return runCatching { JSON.parseToJsonElement(String(Crypto.unb64(parts[1]))).jsonObject }.getOrNull()
    }
}
