package mayday.shared.application.http

import io.micrometer.context.ThreadLocalAccessor
import mayday.audit.domain.model.AuditContext

/** Lets Micrometer context propagation carry the [AuditContext] of a request into its handler coroutine. */
class AuditContextAccessor : ThreadLocalAccessor<AuditContext> {
    override fun key() = KEY

    override fun getValue(): AuditContext? = AuditContext.current.get()

    override fun setValue(value: AuditContext) = AuditContext.current.set(value)

    override fun setValue() = AuditContext.current.remove()

    companion object {
        const val KEY = "mayday.audit.context"
    }
}
