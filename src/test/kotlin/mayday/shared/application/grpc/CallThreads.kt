package mayday.shared.application.grpc

import io.grpc.Metadata
import java.util.concurrent.ConcurrentHashMap

/** Records on which kind of thread each gRPC call starts, per transport ("native" or "in-process"). */
class CallThreads : io.grpc.ServerInterceptor {
    val virtual = ConcurrentHashMap<String, MutableSet<Boolean>>()

    override fun <Q, R> interceptCall(
        call: io.grpc.ServerCall<Q, R>,
        headers: Metadata,
        next: io.grpc.ServerCallHandler<Q, R>,
    ): io.grpc.ServerCall.Listener<Q> {
        val transport =
            if (call.attributes.get(
                    io.grpc.Grpc.TRANSPORT_ATTR_REMOTE_ADDR,
                ) is java.net.InetSocketAddress
            ) {
                "native"
            } else {
                "in-process"
            }
        virtual.computeIfAbsent(transport) { ConcurrentHashMap.newKeySet() } += Thread.currentThread().isVirtual
        return next.startCall(call, headers)
    }
}
