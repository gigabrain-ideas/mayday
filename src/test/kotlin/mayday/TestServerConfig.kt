package mayday

import mayday.shared.application.grpc.CallThreads
import mayday.shared.application.grpc.GrpcPort
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.grpc.server.GlobalServerInterceptor

/** The probes of a [ServerContract]: the threads that serve gRPC calls and the bound gRPC port. */
@TestConfiguration(proxyBeanMethods = false)
class TestServerConfig {
    @Bean @GlobalServerInterceptor
    fun callThreads() = CallThreads()

    @Bean fun grpcPort() = GrpcPort()
}
