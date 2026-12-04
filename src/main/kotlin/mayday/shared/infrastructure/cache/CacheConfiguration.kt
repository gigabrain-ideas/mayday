package mayday.shared.infrastructure.cache

import com.github.benmanes.caffeine.cache.Caffeine
import mayday.agents.domain.secondary.AGENT_CLIENTS_CACHE
import mayday.alerting.domain.secondary.ALERT_PAGES_CACHE
import mayday.incidents.domain.secondary.INCIDENT_PAGES_CACHE
import mayday.organization.domain.secondary.SIGN_INS_CACHE
import mayday.organization.domain.secondary.USERS_CACHE
import org.springframework.boot.cache.autoconfigure.CacheManagerCustomizer
import org.springframework.cache.annotation.EnableCaching
import org.springframework.cache.caffeine.CaffeineCacheManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * The read caches of the storage ports, in Caffeine. Async mode, because the ports are suspend functions.
 * Identity rows live [IDENTITY_TTL]: a write that skips the cache (SCIM, group sync, a disabled user) shows after at most that time.
 * List pages live [PAGES_TTL]: each save evicts them, and the TTL bounds anything else.
 */
@Configuration(proxyBeanMethods = false)
@EnableCaching
class CacheConfiguration {
    @Bean
    fun storageCaches() =
        CacheManagerCustomizer<CaffeineCacheManager> { manager ->
            manager.setAsyncCacheMode(true)
            manager.registerCustomCache(
                USERS_CACHE,
                Caffeine
                    .newBuilder()
                    .expireAfterWrite(IDENTITY_TTL)
                    .maximumSize(IDENTITY_ENTRIES)
                    .buildAsync(),
            )
            manager.registerCustomCache(
                SIGN_INS_CACHE,
                Caffeine
                    .newBuilder()
                    .expireAfterWrite(IDENTITY_TTL)
                    .maximumSize(IDENTITY_ENTRIES)
                    .buildAsync(),
            )
            manager.registerCustomCache(
                AGENT_CLIENTS_CACHE,
                Caffeine
                    .newBuilder()
                    .expireAfterWrite(IDENTITY_TTL)
                    .maximumSize(PAGE_ENTRIES)
                    .buildAsync(),
            )
            manager.registerCustomCache(
                ALERT_PAGES_CACHE,
                Caffeine
                    .newBuilder()
                    .expireAfterWrite(PAGES_TTL)
                    .maximumSize(PAGE_ENTRIES)
                    .buildAsync(),
            )
            manager.registerCustomCache(
                INCIDENT_PAGES_CACHE,
                Caffeine
                    .newBuilder()
                    .expireAfterWrite(PAGES_TTL)
                    .maximumSize(PAGE_ENTRIES)
                    .buildAsync(),
            )
        }

    companion object {
        val IDENTITY_TTL: Duration = Duration.ofSeconds(5)
        val PAGES_TTL: Duration = Duration.ofSeconds(30)
        const val IDENTITY_ENTRIES = 100_000L
        const val PAGE_ENTRIES = 1_000L
    }
}
