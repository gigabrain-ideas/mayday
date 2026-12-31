package mayday.audit.domain.model

import kotlinx.coroutines.currentCoroutineContext
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

const val AUDIT_SCHEMA = "mayday.audit.v1"

enum class AuditCategory {
    AUTHENTICATION,
    AUTHORIZATION,
    TOKEN,
    IDENTITY,
    POLICY,
    AGENT,
    ALERT,
    INCIDENT,
    CONFIGURATION,
    SYSTEM,
}

enum class AuditOutcome {
    SUCCESS,
    DENIED,
    FAILURE,
    ;

    companion object {
        private val REFUSALS = setOf("forbidden", "unauthenticated", "locked")

        /** The outcome of a call that ended with the domain error [code]. A call without an error has no code. */
        fun of(code: String?): AuditOutcome =
            when (code) {
                null -> SUCCESS
                in REFUSALS -> DENIED
                else -> FAILURE
            }
    }
}

/** A person, an agent, Mayday itself, or a caller without valid credentials. [type]: user, agent, system, anonymous. */
data class AuditParty(
    val type: String,
    val id: String,
    val name: String? = null,
    val email: String? = null,
) {
    constructor(type: String, id: UUID, name: String? = null, email: String? = null) : this(type, id.toString(), name, email)

    companion object {
        val system = AuditParty("system", "system", "Mayday")
        val anonymous = AuditParty("anonymous", "anonymous")
    }
}

/** Who acts and on whose behalf. [credential]: session, api_token, delegated_token, sso_token, scim_token. */
data class AuditActor(
    val actor: AuditParty,
    val onBehalfOf: AuditParty? = null,
    val role: String? = null,
    val scopes: List<String> = emptyList(),
    val runId: UUID? = null,
    val credential: String? = null,
) {
    companion object {
        val system = AuditActor(AuditParty.system, role = "ADMIN")
        val anonymous = AuditActor(AuditParty.anonymous)
    }
}

data class AuditTarget(
    val type: String,
    val id: String,
    val name: String? = null,
) {
    constructor(type: String, id: UUID, name: String? = null) : this(type, id.toString(), name)
}

/** [channel]: grpc, grpc-web, http, mcp, scim, slack, msteams, internal-agent, internal. */
data class AuditSource(
    val channel: String,
    val ip: String? = null,
    val forwardedFor: String? = null,
    val userAgent: String? = null,
) {
    companion object {
        val internal = AuditSource("internal")
    }
}

/** What a bounded context reports. [AuditLog] adds the time, instance, sequence number and hash. */
data class AuditEntry(
    val category: AuditCategory,
    val action: String,
    val by: AuditActor,
    val outcome: AuditOutcome = AuditOutcome.SUCCESS,
    val target: AuditTarget? = null,
    val teams: List<UUID> = emptyList(),
    val details: Map<String, String> = emptyMap(),
    val reason: String? = null,
    val source: AuditSource? = null,
    val traceId: String? = null,
    /** An allowed read. Mayday drops it when MAYDAY_AUDIT_READS is false. */
    val read: Boolean = false,
)

/** One line of the audit stream. The schema is stable: fields are only added. */
data class AuditRecord(
    val schema: String = AUDIT_SCHEMA,
    val id: String,
    val time: Instant,
    val instance: String,
    val seq: Long,
    val category: AuditCategory,
    val action: String,
    val outcome: AuditOutcome,
    val reason: String? = null,
    val actor: AuditParty,
    val onBehalfOf: AuditParty? = null,
    val role: String? = null,
    val scopes: List<String> = emptyList(),
    val runId: String? = null,
    val credential: String? = null,
    val target: AuditTarget? = null,
    val teams: List<String> = emptyList(),
    val source: AuditSource,
    val traceId: String? = null,
    val details: Map<String, String> = emptyMap(),
    /** Hash of the previous record of this instance; empty for the first record. */
    val prev: String,
    /** HMAC-SHA256 over this record without [hash], with the audit key. */
    val hash: String? = null,
)

/**
 * Request facts that driving adapters put in the coroutine context or, for thread-bound entry points, in [current].
 * The authenticator sets [caller] when it resolves the credentials, so the adapter can record the request also when
 * the service refuses it.
 */
class AuditContext(
    val source: AuditSource,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AuditContext> {
        /** The context of the request on this thread. Context propagation restores it when a coroutine resumes. */
        val current = ThreadLocal<AuditContext>()
    }

    @Volatile var caller: AuditActor? = null
}

/** The [AuditContext] of the current request. */
suspend fun auditContext(): AuditContext? = currentCoroutineContext()[AuditContext] ?: AuditContext.current.get()
