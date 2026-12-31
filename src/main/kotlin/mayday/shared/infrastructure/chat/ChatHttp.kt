package mayday.shared.infrastructure.chat

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

private const val TRIES = 3
private const val LONGEST_WAIT_SECONDS = 2L

/**
 * Waits and tries again when the chat product limits the rate (HTTP 429), but only for a moment: the pages of other alerts wait too.
 * The answer still has the status 429 when the limit stays.
 */
suspend fun HttpClient.sendWithinLimit(request: HttpRequest): HttpResponse<String> {
    var tries = 1
    while (true) {
        val answer = sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
        if (answer.statusCode() != 429) return answer
        val wait = answer.headers().firstValue("Retry-After")
        val seconds = if (wait.isPresent) wait.get().toLongOrNull() else 1
        if (tries++ == TRIES || seconds == null || seconds > LONGEST_WAIT_SECONDS) return answer
        delay(seconds * 1000)
    }
}
