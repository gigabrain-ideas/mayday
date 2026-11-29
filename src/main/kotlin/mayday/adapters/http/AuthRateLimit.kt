package mayday.adapters.http

import mayday.MaydayProperties
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.CoWebFilter
import org.springframework.web.server.CoWebFilterChain
import org.springframework.web.server.ServerWebExchange
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import mayday.audit.ports.primary.AuditTrail

/**
 * The client address of a request. X-Forwarded-For counts only when the direct peer is a trusted proxy: then the address is the
 * rightmost entry that is not a trusted proxy. A client cannot choose its address by sending the header itself.
 */
class ClientIp(trustedProxies: String) {
    private class Cidr(val net: ByteArray, val bits: Int) {
        fun contains(a: ByteArray): Boolean {
            if (a.size != net.size) return false
            for (i in 0 until bits / 8) if (a[i] != net[i]) return false
            val rest = bits % 8
            if (rest == 0) return true
            val mask = (0xFF shl (8 - rest)) and 0xFF
            return (a[bits / 8].toInt() and mask) == (net[bits / 8].toInt() and mask)
        }
    }

    private val proxies = trustedProxies.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { c ->
        val (ip, bits) = if ('/' in c) c.substringBefore('/') to c.substringAfter('/').toInt() else c to -1
        val addr = InetAddress.getByName(ip).address
        Cidr(addr, if (bits < 0) addr.size * 8 else bits)
    }

    private fun trusted(ip: String) = runCatching { InetAddress.getByName(ip).address }.getOrNull()?.let { a -> proxies.any { it.contains(a) } } == true

    fun resolve(peer: String?, forwardedFor: String?): String? {
        if (peer == null || forwardedFor.isNullOrBlank() || !trusted(peer)) return peer
        val hops = forwardedFor.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return hops.lastOrNull { !trusted(it) } ?: hops.firstOrNull() ?: peer
    }
}

/** Token buckets by key: [burst] requests at once, refilled to [perMinute] a minute. Bounded memory. */
class RateLimiter(private val perMinute: Int, private val burst: Int = perMinute, private val now: () -> Long = System::nanoTime) {
    private class Bucket(var tokens: Double, var at: Long)
    private val buckets = ConcurrentHashMap<String, Bucket>()

    /** True when the request may pass. */
    fun allow(key: String): Boolean {
        val t = now()
        if (buckets.size > MAX_KEYS) buckets.entries.removeIf { (t - it.value.at) > 60_000_000_000L }
        val b = buckets.computeIfAbsent(key) { Bucket(burst.toDouble(), t) }
        synchronized(b) {
            b.tokens = minOf(burst.toDouble(), b.tokens + (t - b.at) / 60_000_000_000.0 * perMinute)
            b.at = t
            if (b.tokens < 1) return false
            b.tokens -= 1
            return true
        }
    }

    /** Seconds until the next request of [key] may pass. */
    fun retryAfter(): Long = maxOf(1, 60L / maxOf(1, perMinute))

    companion object { private const val MAX_KEYS = 100_000 }
}

/**
 * Sign-in and token endpoints are open to the internet. Each client address gets [MaydayProperties.authRatePerMinute] requests a
 * minute; above that, 429 with Retry-After. One audit record per address and minute reports the refusals, so a flood cannot fill the
 * audit stream.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
class AuthRateLimit(props: MaydayProperties, private val audit: AuditTrail) : CoWebFilter() {
    private val ip = ClientIp(props.trustedProxies)
    private val limiter = RateLimiter(props.authRatePerMinute)
    private val reported = ConcurrentHashMap<String, Long>()

    override suspend fun filter(exchange: ServerWebExchange, chain: CoWebFilterChain) {
        val path = exchange.request.path.pathWithinApplication().value()
        if (!path.startsWith("/auth/") && path != "/oauth/token") return chain.filter(exchange)
        val req = exchange.request
        val client = ip.resolve(req.remoteAddress?.let { it.address?.hostAddress ?: it.hostString }, req.headers.getFirst("X-Forwarded-For")) ?: "unknown"
        if (limiter.allow(client)) return chain.filter(exchange)
        report(client, path)
        exchange.response.statusCode = HttpStatus.TOO_MANY_REQUESTS
        exchange.response.headers.set("Retry-After", limiter.retryAfter().toString())
    }

    private fun report(client: String, path: String) {
        val minute = System.currentTimeMillis() / 60_000
        if (reported.put(client, minute) == minute) return
        if (reported.size > 100_000) reported.clear()
        audit.emit(AuditEntry(AuditCategory.AUTHENTICATION, "auth.rate_limited", AuditActor.anonymous, AuditOutcome.DENIED,
            reason = "rate_limited", details = mapOf("client_ip" to client, "path" to path)))
    }
}
