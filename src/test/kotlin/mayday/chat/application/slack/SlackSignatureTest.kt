package mayday.chat.application.slack

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Only Slack can send commands to Mayday. The values are the worked example of the Slack documentation. */
class SlackSignatureTest {
    private val sent = 1531420618L
    private val body =
        (
            "token=xyzz0WbapA4vBCDEFasx0q6G&team_id=T1DC2JH3J&team_domain=testteamnow&channel_id=G8PSS9T3V&channel_name=foobar" +
                "&user_id=U2CERLKJA&user_name=roadrunner&command=%2Fwebhook-collect&text=" +
                "&response_url=https%3A%2F%2Fhooks.slack.com%2Fcommands%2FT1DC2JH3J%2F397700885554%2F96rGlfmibIGlgcZRskXaIFfN" +
                "&trigger_id=398738663015.47445629121.803a0bc887a14d10d2c447fce8b6703c"
        ).toByteArray()
    private val signed = "v0=a2114d57b48eac39b9ad189dd8316235a7b4a8d21a10bd27519666489c69b503"

    private fun valid(
        secondsLater: Long = 0,
        secret: String = "8f742231b10e8888abcd99yyyzzz85a5",
        timestamp: String? = "$sent",
        signature: String? = signed,
        body: ByteArray = this.body,
    ) = SlackSignature(secret, Clock.fixed(Instant.ofEpochSecond(sent + secondsLater), ZoneOffset.UTC)).valid(timestamp, signature, body)

    @Test
    fun `Mayday accepts a request that Slack signed`() = assertTrue(valid())

    @Test
    fun `Mayday refuses a changed body, another secret, a changed time and a request with no signature`() {
        assertFalse(valid(body = body + '1'.code.toByte()))
        assertFalse(valid(secret = "another"))
        assertFalse(valid(timestamp = "${sent + 1}"))
        assertFalse(valid(timestamp = "soon"))
        assertFalse(valid(timestamp = null))
        assertFalse(valid(signature = null))
    }

    @Test
    fun `a copy of a request works for 5 minutes only, before and after`() {
        assertTrue(valid(secondsLater = 300))
        assertFalse(valid(secondsLater = 301))
        assertTrue(valid(secondsLater = -300))
        assertFalse(valid(secondsLater = -301))
    }
}
