package mayday.shared.domain.secondary.postgres

import mayday.ComponentTest
import mayday.shared.domain.secondary.StoreContract
import mayday.shared.infrastructure.testcontainers.PostgresTest
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import org.springframework.test.annotation.DirtiesContext

/** One context for the class: each test starts on a cleaned and migrated database with empty caches. */
@ComponentTest
@PostgresTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PostgresStoreContractTest : StoreContract() {
    @Autowired private lateinit var flyway: Flyway
    @Autowired private lateinit var caches: CacheManager

    @BeforeEach
    fun emptyDatabase() {
        flyway.clean()
        flyway.migrate()
        caches.cacheNames.forEach { caches.getCache(it)?.invalidate() }
    }
}
