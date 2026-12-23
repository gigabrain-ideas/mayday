package mayday.shared.application.grpc

import com.google.protobuf.Empty
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.ServerCall
import io.grpc.ServiceDescriptor
import io.grpc.Status
import io.grpc.protobuf.ProtoUtils
import mayday.api.v1.AgentRunServiceGrpc
import mayday.api.v1.AgentServiceGrpc
import mayday.api.v1.AlertServiceGrpc
import mayday.api.v1.AuditServiceGrpc
import mayday.api.v1.AuthServiceGrpc
import mayday.api.v1.DirectoryServiceGrpc
import mayday.api.v1.EscalationServiceGrpc
import mayday.api.v1.EventServiceGrpc
import mayday.api.v1.HistoryServiceGrpc
import mayday.api.v1.IncidentServiceGrpc
import mayday.api.v1.OnCallServiceGrpc
import mayday.api.v1.PolicyServiceGrpc
import mayday.api.v1.ReportServiceGrpc
import mayday.api.v1.RunbookServiceGrpc
import mayday.api.v1.UserServiceGrpc
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.primary.AuditTrail
import mayday.shared.domain.secondary.Telemetry
import kotlin.test.Test
import kotlin.test.assertEquals

/** MAYDAY_AUDIT_READS=false drops the allowed reads from the audit stream, so each call is classed as a read or a change. */
class AuditInterceptorContractTest {
    private val entries = mutableListOf<AuditEntry>()
    private val interceptor =
        AuditInterceptor(
            object : AuditTrail {
                override fun emit(entry: AuditEntry) {
                    entries += entry
                }
            },
            Telemetry.noop,
        )

    private class Call(
        private val method: MethodDescriptor<*, *>,
    ) : ServerCall<Any, Any>() {
        override fun request(numMessages: Int) = Unit

        override fun sendHeaders(headers: Metadata) = Unit

        override fun sendMessage(message: Any) = Unit

        override fun close(
            status: Status,
            trailers: Metadata,
        ) = Unit

        override fun isCancelled() = false

        @Suppress("UNCHECKED_CAST")
        override fun getMethodDescriptor() = method as MethodDescriptor<Any, Any>
    }

    private fun recordedAsRead(method: MethodDescriptor<*, *>): Boolean {
        entries.clear()
        interceptor.interceptCall(Call(method), Metadata()) { call, _ ->
            call.close(Status.OK, Metadata())
            object : ServerCall.Listener<Any>() {}
        }
        return entries.single().read
    }

    private val services: List<ServiceDescriptor> =
        listOf(
            AgentRunServiceGrpc.getServiceDescriptor(),
            AgentServiceGrpc.getServiceDescriptor(),
            AlertServiceGrpc.getServiceDescriptor(),
            AuditServiceGrpc.getServiceDescriptor(),
            AuthServiceGrpc.getServiceDescriptor(),
            DirectoryServiceGrpc.getServiceDescriptor(),
            EscalationServiceGrpc.getServiceDescriptor(),
            EventServiceGrpc.getServiceDescriptor(),
            HistoryServiceGrpc.getServiceDescriptor(),
            IncidentServiceGrpc.getServiceDescriptor(),
            OnCallServiceGrpc.getServiceDescriptor(),
            PolicyServiceGrpc.getServiceDescriptor(),
            ReportServiceGrpc.getServiceDescriptor(),
            RunbookServiceGrpc.getServiceDescriptor(),
            UserServiceGrpc.getServiceDescriptor(),
        )

    @Test
    fun `the calls that get, list, count or watch data are reads and every other call of the API is a change`() {
        val reads = Regex("(Get|List|Count)[A-Z].*|WhoAmI|Subscribe")
        val methods = services.flatMap { it.methods }

        assertEquals(
            methods.map { it.bareMethodName }.filter { reads.matches(it!!) },
            methods.filter(::recordedAsRead).map { it.bareMethodName },
        )
    }

    @Test
    fun `a call that nobody classed is recorded as a change, whatever its name`() {
        val marshaller = ProtoUtils.marshaller(Empty.getDefaultInstance())
        val unknown =
            MethodDescriptor
                .newBuilder(marshaller, marshaller)
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName("mayday.v1.AlertService/GetAndDeleteAlert")
                .build()

        assertEquals(false, recordedAsRead(unknown))
    }
}
