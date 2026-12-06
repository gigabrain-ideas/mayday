package mayday.shared.domain.secondary.inmemory

import mayday.ComponentTest
import mayday.shared.domain.secondary.AdapterStore
import mayday.shared.domain.secondary.StoreContract
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import org.springframework.test.annotation.DirtiesContext

/** One context for the class: each test starts on an empty store with empty caches. */
@ComponentTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MemoryStoreContractTest
    @Autowired
    constructor(
        private val store: AdapterStore,
        private val caches: CacheManager,
    ) : StoreContract() {
        @BeforeEach
        fun emptyStore() = emptied(store, caches)
    }

fun emptied(
    store: AdapterStore,
    caches: CacheManager,
) {
    (store as MemoryStore).clear()
    caches.cacheNames.forEach { caches.getCache(it)?.invalidate() }
}
