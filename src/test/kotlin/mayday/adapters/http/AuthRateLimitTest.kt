package mayday.adapters.http

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Sign-in and token endpoints are limited per client address; a client cannot choose its address with X-Forwarded-For. */
class AuthRateLimitTest {
    @Test
    fun `x-forwarded-for counts only behind a trusted proxy`() {
        val ip = mayday.adapters.http.ClientIp("10.0.0.0/8, 192.168.1.5")
        kotlin.test.assertEquals("203.0.113.9", ip.resolve("203.0.113.9", "1.2.3.4"), "an untrusted peer cannot spoof its address")
        kotlin.test.assertEquals("198.51.100.7", ip.resolve("10.1.2.3", "1.2.3.4, 198.51.100.7, 10.9.9.9"), "rightmost untrusted hop")
        kotlin.test.assertEquals("198.51.100.7", ip.resolve("192.168.1.5", "198.51.100.7"))
        kotlin.test.assertEquals("10.1.2.3", ip.resolve("10.1.2.3", null))
        kotlin.test.assertEquals("203.0.113.9", mayday.adapters.http.ClientIp("").resolve("203.0.113.9", "1.2.3.4"))
    }

    @Test
    fun `a client over its budget is refused until the bucket refills`() {
        var t = 0L
        val limiter = mayday.adapters.http.RateLimiter(perMinute = 60, burst = 3) { t }
        repeat(3) { assertTrue(limiter.allow("a")) }
        assertFalse(limiter.allow("a"))
        assertTrue(limiter.allow("b"), "other clients keep their own budget")
        t += 1_000_000_000L
        assertTrue(limiter.allow("a"), "one request a second at 60 a minute")
        assertFalse(limiter.allow("a"))
    }
}
