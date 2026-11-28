package mayday.adapters.grpc

import io.grpc.BindableService
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.kotlin.ClientCalls
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.reactor.asFlux
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.http.MediaType
import org.springframework.http.ReactiveHttpOutputMessage
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext
import org.springframework.web.reactive.function.BodyInserter
import org.springframework.web.reactive.function.server.RequestPredicates
import org.springframework.web.reactive.function.server.ServerRequest
import org.springframework.web.reactive.function.server.ServerResponse
import org.springframework.web.reactive.function.server.awaitBody
import org.springframework.web.reactive.function.server.buildAndAwait
import org.springframework.web.reactive.function.server.coRouter
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLEncoder
import java.nio.ByteBuffer

/**
 * gRPC-Web for browsers on the HTTP port. Each call goes through an in-process channel to the gRPC server,
 * so browsers and native clients use the same services, interceptors and authentication.
 * Supported: binary gRPC-Web (application/grpc-web, application/grpc-web+proto), unary and server-streaming calls.
 * Calls spread over a few channels: one in-process channel serializes all calls on its locks.
 */
class GrpcWebBridge(services: List<BindableService>, inProcessName: String, private val telemetry: mayday.shared.Telemetry = mayday.shared.Telemetry.noop) : DisposableBean {
    private val channels: List<ManagedChannel> = List(CHANNELS) { InProcessChannelBuilder.forName(inProcessName).directExecutor().build() }
    private val channel: ManagedChannel get() = channels[java.util.concurrent.ThreadLocalRandom.current().nextInt(channels.size)]
    private val methods: Map<String, MethodDescriptor<ByteArray, ByteArray>> = services
        .flatMap { it.bindService().methods }
        .map { it.methodDescriptor }
        .filter { it.type == MethodDescriptor.MethodType.UNARY || it.type == MethodDescriptor.MethodType.SERVER_STREAMING }
        .associate { "/${it.fullMethodName}" to it.toBuilder(Bytes, Bytes).build() }
    private val buffers = DefaultDataBufferFactory.sharedInstance

    suspend fun handle(request: ServerRequest): ServerResponse {
        val method = methods[request.path()] ?: return ServerResponse.notFound().buildAndAwait()
        // The route pattern is the same for all methods. The method path (a fixed set) names the server span and the uri metric tag.
        ServerRequestObservationContext.findCurrent(request.exchange().attributes).ifPresent { it.pathPattern = request.path() }
        val message = unframe(request.awaitBody<ByteArray>()) ?: return ServerResponse.badRequest().buildAndAwait()
        val headers = Metadata()
        request.headers().firstHeader("Authorization")?.let { headers.put(Grpc.AUTHORIZATION, it) }
        request.headers().firstHeader("Cookie")?.let { headers.put(Grpc.COOKIE, it) }
        headers.put(AuditHeaders.CHANNEL, "grpc-web")
        request.remoteAddress().orElse(null)?.let { a -> (a.address?.hostAddress ?: a.hostString)?.let { headers.put(AuditHeaders.CLIENT_IP, it) } }
        request.headers().firstHeader("X-Forwarded-For")?.let { headers.put(AuditHeaders.FORWARDED_FOR, it.take(300)) }
        request.headers().firstHeader("User-Agent")?.let { headers.put(AuditHeaders.CLIENT_USER_AGENT, it.take(300)) }
        traceHeaders().forEach { (k, v) -> headers.put(Metadata.Key.of(k, Metadata.ASCII_STRING_MARSHALLER), v) }

        val replies: Flow<ByteArray> = when (method.type) {
            MethodDescriptor.MethodType.UNARY -> flow { emit(ClientCalls.unaryRpc(channel, method, message, headers = headers)) }
            else -> ClientCalls.serverStreamingRpc(channel, method, message, headers = headers)
        }
        var trailer: ByteArray = trailerFrame(Status.OK, Metadata())
        val frames = flow {
            replies.catch { e ->
                val se = e as? StatusException ?: StatusException(Status.fromThrowable(e))
                trailer = trailerFrame(se.status, se.trailers ?: Metadata())
            }.collect { emit(frame(0, it)) }
            emit(trailer)
        }

        val response = ServerResponse.ok().contentType(GRPC_WEB_PROTO).header("Cache-Control", "no-store")
        if (method.type == MethodDescriptor.MethodType.UNARY) {
            val parts = ArrayList<ByteArray>(2)
            frames.collect { parts += it }
            val body = if (parts.size == 1) parts[0] else ByteArray(parts.sumOf { it.size }).also { b -> var p = 0; parts.forEach { it.copyInto(b, p); p += it.size } }
            return response.contentLength(body.size.toLong()).bodyValue(body).awaitSingle()
        }
        return response.header("X-Accel-Buffering", "no").body(flushEach(frames.map { buffers.wrap(it) as DataBuffer }.asFlux())).awaitSingle()
    }

    /** The server span lives in the Reactor context; a coroutine does not restore it on its thread. */
    private suspend fun traceHeaders(): Map<String, String> {
        val reactor = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.reactor.ReactorContext]?.context
            ?: return telemetry.propagationHeaders()
        return snapshots.captureFrom(reactor).setThreadLocals().use { telemetry.propagationHeaders() }
    }

    private val snapshots = io.micrometer.context.ContextSnapshotFactory.builder().build()

    override fun destroy() {
        channels.forEach { it.shutdownNow() }
    }

    private fun flushEach(frames: Flux<DataBuffer>) =
        BodyInserter<Flux<DataBuffer>, ReactiveHttpOutputMessage> { out, _ -> out.writeAndFlushWith(frames.map { Mono.just(it) }) }

    private fun unframe(body: ByteArray): ByteArray? {
        if (body.size < 5 || body[0].toInt() and 0x80 != 0) return null
        val len = ByteBuffer.wrap(body, 1, 4).int
        if (len < 0 || len > body.size - 5) return null
        return body.copyOfRange(5, 5 + len)
    }

    private fun frame(flag: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(5 + payload.size).put(flag.toByte()).putInt(payload.size).put(payload).array()

    private fun trailerFrame(status: Status, trailers: Metadata): ByteArray {
        val text = buildString {
            append("grpc-status: ${status.code.value()}\r\n")
            status.description?.let { append("grpc-message: ${URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20")}\r\n") }
            trailers.keys().filter { !it.endsWith(Metadata.BINARY_HEADER_SUFFIX) }.forEach { k ->
                trailers.get(Metadata.Key.of(k, Metadata.ASCII_STRING_MARSHALLER))?.let { append("$k: $it\r\n") }
            }
        }
        return frame(0x80, text.toByteArray(Charsets.US_ASCII))
    }

    private object Bytes : MethodDescriptor.Marshaller<ByteArray> {
        override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
        override fun parse(stream: InputStream): ByteArray = stream.readAllBytes()
    }

    companion object {
        val GRPC_WEB_PROTO = MediaType("application", "grpc-web+proto")
        private val CHANNELS = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    }
}

@Configuration(proxyBeanMethods = false)
class GrpcWebRoutes {
    @Bean
    fun grpcWebBridge(services: List<BindableService>, @Value("\${spring.grpc.server.inprocess.name}") name: String, telemetry: mayday.shared.Telemetry) =
        GrpcWebBridge(services, name, telemetry)

    @Bean
    fun grpcWebRouter(bridge: GrpcWebBridge) = coRouter {
        val grpcWeb = RequestPredicates.headers { h -> h.contentType().map { it.type == "application" && it.subtype in SUBTYPES }.orElse(false) }
        (POST("/{service:mayday\\.v1\\.[A-Za-z]+}/{method}") and grpcWeb).invoke(bridge::handle)
    }

    private companion object {
        val SUBTYPES = setOf("grpc-web", "grpc-web+proto")
    }
}

/**
 * Both gRPC servers (native and in-process) run calls on virtual threads: the default cached pool grew to 1,204 threads at
 * 3,000 users. Native connections get limits, so one client cannot hold unlimited calls or keep a connection for ever.
 */
@Configuration(proxyBeanMethods = false)
class GrpcServerLimits {
    private val executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()

    @Bean
    fun nettyServerLimits() = org.springframework.grpc.server.ServerBuilderCustomizer<io.grpc.netty.NettyServerBuilder> {
        it.executor(executor)
            .maxConcurrentCallsPerConnection(100)
            .keepAliveTime(60, java.util.concurrent.TimeUnit.SECONDS)
            .keepAliveTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .permitKeepAliveTime(20, java.util.concurrent.TimeUnit.SECONDS)
            .maxConnectionAge(30, java.util.concurrent.TimeUnit.MINUTES)
            .maxConnectionAgeGrace(5, java.util.concurrent.TimeUnit.MINUTES)
            .maxConnectionIdle(10, java.util.concurrent.TimeUnit.MINUTES)
    }

    @Bean
    fun inProcessServerExecutor() = org.springframework.grpc.server.ServerBuilderCustomizer<io.grpc.inprocess.InProcessServerBuilder> { it.executor(executor) }
}
