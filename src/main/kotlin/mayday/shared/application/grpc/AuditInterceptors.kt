package mayday.shared.application.grpc

import com.google.protobuf.Descriptors
import com.google.protobuf.Message
import io.grpc.Context
import io.grpc.Contexts
import io.grpc.ForwardingServerCall
import io.grpc.ForwardingServerCallListener
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.kotlin.CoroutineContextServerInterceptor
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditContext
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditSource
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.secondary.Telemetry
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.grpc.server.GlobalServerInterceptor
import org.springframework.stereotype.Component
import java.net.InetSocketAddress
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import io.grpc.Grpc as IoGrpc

object AuditHeaders {
    /** Set by the gateway or another proxy. Recorded as the caller claims it, next to the real peer address. */
    val FORWARDED_FOR: Metadata.Key<String> = Metadata.Key.of("x-forwarded-for", Metadata.ASCII_STRING_MARSHALLER)
    val USER_AGENT: Metadata.Key<String> = Metadata.Key.of("user-agent", Metadata.ASCII_STRING_MARSHALLER)
    val CONTEXT: Context.Key<AuditContext> = Context.key("mayday-audit")
}

/**
 * Records every gRPC call (native clients, and browsers through the gRPC-Web gateway) as an authorization decision: the method, the identifiers in the request,
 * the caller as the authenticator resolved it, and the result. Allowed reads follow MAYDAY_AUDIT_READS.
 * It runs outside Spring gRPC security, so it records refused tokens too. The translated status keeps the domain error as its cause.
 */
@Component
@GlobalServerInterceptor
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class AuditInterceptor(
    private val audit: AuditTrail,
    private val telemetry: Telemetry,
) : ServerInterceptor {
    override fun <Q, R> interceptCall(
        call: ServerCall<Q, R>,
        headers: Metadata,
        next: ServerCallHandler<Q, R>,
    ): ServerCall.Listener<Q> {
        val ctx = AuditContext(source(call, headers))
        if (headers.containsKey(Grpc.AUTHORIZATION)) ctx.caller = AuditActor.anonymous.copy(credential = "access_token")
        val traceId = telemetry.currentTraceId().ifEmpty { null }
        var request: Any? = null
        val audited =
            object : ForwardingServerCall.SimpleForwardingServerCall<Q, R>(call) {
                override fun close(
                    status: Status,
                    trailers: Metadata,
                ) {
                    runCatching { record(call.methodDescriptor.fullMethodName, ctx, request, status, traceId) }
                    super.close(status, trailers)
                }
            }
        val listener = Contexts.interceptCall(Context.current().withValue(AuditHeaders.CONTEXT, ctx), audited, headers, next)
        return object : ForwardingServerCallListener.SimpleForwardingServerCallListener<Q>(listener) {
            override fun onMessage(message: Q) {
                if (request == null) request = message
                super.onMessage(message)
            }
        }
    }

    private fun source(
        call: ServerCall<*, *>,
        headers: Metadata,
    ): AuditSource {
        val remote = call.attributes.get(IoGrpc.TRANSPORT_ATTR_REMOTE_ADDR) as? InetSocketAddress
        return AuditSource(
            "grpc",
            remote?.let { it.address?.hostAddress ?: it.hostString },
            headers.get(AuditHeaders.FORWARDED_FOR)?.take(300),
            headers.get(AuditHeaders.USER_AGENT)?.take(300),
        )
    }

    private fun record(
        fullMethod: String,
        ctx: AuditContext,
        request: Any?,
        status: Status,
        traceId: String?,
    ) {
        val service = fullMethod.substringAfterLast('.').substringBefore('/')
        val method = fullMethod.substringAfter('/')
        val code = (status.cause as? DomainException)?.code
        val closed = status.code == Status.Code.CANCELLED && code == null
        val outcome = AuditOutcome.of(if (status.isOk || closed) null else code ?: codeOf(status))
        val fields = (request as? Message)?.let(::identifiers).orEmpty()
        val targetId = fields["id"] ?: fields.entries.firstOrNull { it.key.endsWith("_ref") || it.key.endsWith("_id") }?.value
        audit.emit(
            AuditEntry(
                category = AuditCategory.AUTHORIZATION,
                action = "grpc:$service/$method",
                by = ctx.caller ?: AuditActor.anonymous,
                outcome = outcome,
                target = targetId?.let { AuditTarget(service.removeSuffix("Service").lowercase(), it) },
                details = fields.mapKeys { "req.${it.key}" } + if (closed) mapOf("status" to "cancelled") else emptyMap(),
                reason = if (outcome == AuditOutcome.SUCCESS) null else code ?: status.code.name.lowercase(),
                source = ctx.source,
                traceId = traceId,
                read = "$service/$method" in READS,
            ),
        )
    }

    companion object {
        /** The calls that change nothing. A call that is not here counts as a change, so the audit stream always keeps it. */
        private val READS =
            setOf(
                "AgentRunService/GetRun",
                "AgentRunService/ListRuns",
                "AgentService/GetAgent",
                "AgentService/GetLlm",
                "AgentService/ListAgents",
                "AgentService/ListEligibleAgents",
                "AgentService/ListMcpServers",
                "AlertService/CountAlerts",
                "AlertService/GetAlert",
                "AlertService/ListAlertDefinitions",
                "AlertService/ListAlerts",
                "AuditService/GetAuditStatus",
                "AuthService/GetAuthConfig",
                "AuthService/GetMe",
                "AuthService/WhoAmI",
                "DirectoryService/ListProjects",
                "DirectoryService/ListTeamMembers",
                "DirectoryService/ListTeams",
                "EscalationService/GetEscalation",
                "EscalationService/GetPolicy",
                "EscalationService/ListPolicies",
                "EventService/Subscribe",
                "HistoryService/ListActivity",
                "IncidentService/GetIncident",
                "IncidentService/ListIncidents",
                "IncidentService/ListTimeline",
                "OnCallService/GetOnCall",
                "OnCallService/GetSchedule",
                "OnCallService/ListOverrides",
                "OnCallService/ListPeriods",
                "OnCallService/ListSchedules",
                "PolicyService/GetSettings",
                "PolicyService/ListChangeRequests",
                "ReportService/GetReport",
                "RunbookService/GetRunbook",
                "RunbookService/ListRunbooks",
                "UserService/ListUsers",
            )
        private val NAMES = setOf("id", "key", "scope", "team", "email", "action", "role", "enforcement")

        /** The domain error code of a status that the domain did not raise. */
        private fun codeOf(status: Status) =
            when (status.code) {
                Status.Code.PERMISSION_DENIED -> "forbidden"
                Status.Code.UNAUTHENTICATED -> "unauthenticated"
                else -> status.code.name.lowercase()
            }

        /** Identifiers and enumerated values of the request, never free text or secrets. */
        fun identifiers(m: Message): Map<String, String> =
            m.allFields.entries
                .asSequence()
                .filter { (f, _) -> !f.isRepeated && (f.name in NAMES || f.name.endsWith("_id") || f.name.endsWith("_ref")) }
                .mapNotNull { (f, v) ->
                    when (f.javaType) {
                        Descriptors.FieldDescriptor.JavaType.STRING -> (v as String).takeIf { it.isNotEmpty() }?.take(200)
                        Descriptors.FieldDescriptor.JavaType.ENUM -> (v as Descriptors.EnumValueDescriptor).name
                        else -> null
                    }?.let { f.name to it }
                }.toMap()
    }
}

/** Gives the coroutine of the call the [AuditContext], so the authenticator and the domain can fill it. */
@Component
@GlobalServerInterceptor
@Order(Ordered.HIGHEST_PRECEDENCE + 21)
class AuditContextInterceptor : CoroutineContextServerInterceptor() {
    override fun coroutineContext(
        call: ServerCall<*, *>,
        headers: Metadata,
    ): CoroutineContext = AuditHeaders.CONTEXT.get() ?: EmptyCoroutineContext
}
