package mayday.agents.infrastructure.ratelimit

import java.time.Duration

/** Cooldown after HTTP 429 when the response states none. */
val DEFAULT_COOLDOWN: Duration = Duration.ofMinutes(15)

/**
 * The cooldown that a 429 response states, or null. [header] returns all values of a header (case-insensitive name).
 * The first source that has a value wins:
 * 1. `Retry-After` (RFC 9110): delta seconds or an HTTP date.
 * 2. `retry-after-ms`: milliseconds.
 * 3. `RateLimit` (`t=<seconds>` parameter) and `RateLimit-Reset` (IETF RateLimit header fields).
 * 4. `X-RateLimit-Reset`: delta seconds, or epoch seconds when the value is a time stamp.
 * 5. The longest of the provider reset headers: `anthropic-ratelimit-*-reset` (RFC 3339 time) and
 *    `x-ratelimit-reset-requests` / `x-ratelimit-reset-tokens` (durations such as `6m0s`).
 * 6. A JSON body with a numeric `retry_after` (seconds), at the top level or in `error`.
 * Only header names and JSON structure are read, never message text.
 */
fun statedCooldown(
    header: (String) -> List<String>,
    body: String? = null,
    now: java.time.Instant = java.time.Instant.now(),
): Duration? {
    fun first(name: String) = header(name).firstOrNull { it.isNotBlank() }?.trim()
    first("Retry-After")?.let { v -> parseRetryAfter(v, now)?.let { return it } }
    first("retry-after-ms")?.toDoubleOrNull()?.let { return Duration.ofMillis(it.toLong().coerceAtLeast(0)) }
    first("RateLimit")?.let { v ->
        RATELIMIT_T
            .find(v)
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()
            ?.let { return Duration.ofSeconds(it) }
    }
    first("RateLimit-Reset")?.toLongOrNull()?.let { return Duration.ofSeconds(it.coerceAtLeast(0)) }
    first("X-RateLimit-Reset")?.toLongOrNull()?.let { v ->
        return if (v >
            EPOCH_THRESHOLD
        ) {
            Duration.between(now, java.time.Instant.ofEpochSecond(v)).coerceAtLeast(Duration.ZERO)
        } else {
            Duration.ofSeconds(v.coerceAtLeast(0))
        }
    }
    val resets =
        buildList {
            listOf("requests", "tokens", "input-tokens", "output-tokens").forEach { kind ->
                first("anthropic-ratelimit-$kind-reset")?.let { v ->
                    runCatching {
                        java.time.OffsetDateTime
                            .parse(v)
                            .toInstant()
                    }.getOrNull()?.let { add(Duration.between(now, it).coerceAtLeast(Duration.ZERO)) }
                }
            }
            listOf("requests", "tokens").forEach { kind -> first("x-ratelimit-reset-$kind")?.let(::parseGoDuration)?.let(::add) }
        }
    resets.maxOrNull()?.let { return it }
    val json =
        body
            ?.takeIf {
                it.isNotBlank()
            }?.let {
                runCatching {
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject
                }.getOrNull()
            }
    val seconds =
        json?.let { o ->
            listOf(o, o["error"] as? kotlinx.serialization.json.JsonObject).firstNotNullOfOrNull {
                (it?.get("retry_after") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
            }
        }
    return seconds?.let { Duration.ofMillis((it * 1000).toLong().coerceAtLeast(0)) }
}

private val RATELIMIT_T = Regex("""(?:^|;)\s*t\s*=\s*(\d+)""")
private val GO_DURATION_PART = Regex("""(\d+(?:\.\d+)?)(ms|h|m|s)""")
private const val EPOCH_THRESHOLD = 1_000_000_000L

/** Parses durations such as `1s`, `6m0s`, `1h2m3.5s` or `250ms`. */
internal fun parseGoDuration(v: String): Duration? {
    val s = v.trim()
    if (s.isEmpty() || GO_DURATION_PART.replace(s, "").isNotEmpty()) return null
    var millis = 0.0
    GO_DURATION_PART.findAll(s).forEach { m ->
        val n = m.groupValues[1].toDouble()
        millis +=
            when (m.groupValues[2]) {
                "h" -> n * 3_600_000
                "m" -> n * 60_000
                "s" -> n * 1000
                else -> n
            }
    }
    return Duration.ofMillis(millis.toLong())
}

/** Parses a Retry-After header value (delta seconds or an HTTP date). */
fun parseRetryAfter(
    value: String?,
    now: java.time.Instant = java.time.Instant.now(),
): Duration? {
    val v = value?.trim().orEmpty()
    if (v.isEmpty()) return null
    v.toLongOrNull()?.let { return Duration.ofSeconds(it.coerceAtLeast(0)) }
    return runCatching {
        val at =
            java.time.ZonedDateTime
                .parse(v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
        Duration.between(now, at).takeIf { !it.isNegative } ?: Duration.ZERO
    }.getOrNull()
}
