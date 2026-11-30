package mayday.shared.domain.logic

import java.net.URI

fun isHttpUrl(url: String, needsHost: Boolean = true): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme in setOf("http", "https") && (!needsHost || !uri.host.isNullOrBlank())
}
