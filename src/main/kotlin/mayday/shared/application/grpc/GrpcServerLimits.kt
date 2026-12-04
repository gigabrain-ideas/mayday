package mayday.shared.application.grpc

import io.grpc.netty.NettyServerBuilder
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerExecutorProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.grpc.server.ServerBuilderCustomizer
import java.util.concurrent.Executors

/**
 * The gRPC server runs calls on virtual threads: the default cached pool grew to 1,204 threads at
 * 3,000 users. Keepalive and connection age of native connections
 * are `spring.grpc.server.keepalive.*` in application.yaml; gRPC has no property for the calls per connection.
 */
@Configuration(proxyBeanMethods = false)
class GrpcServerLimits {
    @Bean
    fun grpcServerExecutor(): GrpcServerExecutorProvider {
        val executor = Executors.newVirtualThreadPerTaskExecutor()
        return GrpcServerExecutorProvider { executor }
    }

    @Bean
    fun nettyCallsPerConnection() =
        ServerBuilderCustomizer<NettyServerBuilder> {
            it.maxConcurrentCallsPerConnection(MAX_CALLS_PER_CONNECTION)
        }

    private companion object {
        const val MAX_CALLS_PER_CONNECTION = 100
    }
}
