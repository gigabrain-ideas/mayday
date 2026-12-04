package mayday.shared.application.grpc

import org.springframework.context.ApplicationListener
import org.springframework.grpc.server.lifecycle.GrpcServerStartedEvent

/** Captures the port of the network gRPC server (the in-process server reports no port). */
class GrpcPort : ApplicationListener<GrpcServerStartedEvent> {
    @Volatile var port = -1

    override fun onApplicationEvent(event: GrpcServerStartedEvent) {
        if (event.port > 0) port = event.port
    }
}
