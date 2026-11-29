package mayday.shared.domain.model

import kotlin.coroutines.CoroutineContext

/**
 * Work that must go through when the service is overloaded: alert intake and paging. Storage adapters keep a reserve of
 * connections for it, so reads cannot starve it. Mark it with `withContext(CriticalWork)`.
 */
object CriticalWork : CoroutineContext.Element {
    object Key : CoroutineContext.Key<CriticalWork>
    override val key: CoroutineContext.Key<*> get() = Key
}
