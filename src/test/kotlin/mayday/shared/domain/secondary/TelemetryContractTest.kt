package mayday.shared.domain.secondary

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.samplers.Sampler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.secondary.inmemory.InProcessEventBus
import mayday.shared.domain.services.TracedEventBus
import mayday.shared.infrastructure.telemetry.MaydaySampler
import mayday.shared.infrastructure.telemetry.OtelTelemetry
import mayday.shared.infrastructure.telemetry.TelemetryConfiguration
import mayday.shared.infrastructure.telemetry.otlpSignalUrl
import mayday.suspendTest
import org.junit.jupiter.api.AfterEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contract of the Telemetry port, checked against the OpenTelemetry adapter with an in-memory exporter. */
class TelemetryContractTest {
    private val exporter = InMemorySpanExporter.create()

    private fun sdk(sampler: Sampler = Sampler.alwaysOn()) =
        OpenTelemetrySdk
            .builder()
            .setTracerProvider(
                SdkTracerProvider
                    .builder()
                    .setSampler(sampler)
                    .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                    .build(),
            ).build()

    private val sdk = sdk()
    private val telemetry: Telemetry = OtelTelemetry(sdk)

    @AfterEach
    fun close() = sdk.close()

    private fun span(name: String): SpanData = exporter.finishedSpanItems.single { it.name == name }

    @Test
    fun `child spans nest across suspension and dispatcher switches`() =
        suspendTest {
            telemetry.span("parent") {
                yield()
                withContext(Dispatchers.IO) { telemetry.span("io child") { yield() } }
                withContext(Dispatchers.Default) {
                    yield()
                    telemetry.span("default child") { }
                }
                coroutineScope { launch { telemetry.span("launched child") { } } }
            }
            val parent = span("parent")
            for (name in listOf("io child", "default child", "launched child")) {
                assertEquals(parent.spanId, span(name).parentSpanId, name)
                assertEquals(parent.traceId, span(name).traceId, name)
            }
        }

    @Test
    fun `parallel spans do not leak into each other`() =
        suspendTest {
            val aOpen = CompletableDeferred<Unit>()
            val bOpen = CompletableDeferred<Unit>()
            telemetry.span("root") {
                coroutineScope {
                    val a =
                        async(Dispatchers.Default) {
                            telemetry.span("a") {
                                aOpen.complete(Unit)
                                bOpen.await()
                                telemetry.span("a1") { }
                            }
                        }
                    val b =
                        async(Dispatchers.Default) {
                            telemetry.span("b") {
                                bOpen.complete(Unit)
                                aOpen.await()
                                telemetry.span("b1") { }
                            }
                        }
                    a.await()
                    b.await()
                }
            }
            assertEquals(span("a").spanId, span("a1").parentSpanId)
            assertEquals(span("b").spanId, span("b1").parentSpanId)
            assertEquals(span("root").spanId, span("a").parentSpanId)
        }

    @Test
    fun `attributes keep their types and null values are skipped`() =
        suspendTest {
            telemetry.span(
                "typed",
                mapOf("s" to "x", "b" to true, "l" to 7L, "i" to 3, "d" to 1.5, "list" to listOf("a", "b"), "n" to null),
                SpanKind.CLIENT,
            ) {
                it.set("late", 9)
                it.set("skipped", null)
                it.event("happened", mapOf("k" to "v", "z" to null))
            }
            val s = span("typed")
            assertEquals(io.opentelemetry.api.trace.SpanKind.CLIENT, s.kind)
            assertEquals("x", s.attributes.get(AttributeKey.stringKey("s")))
            assertEquals(true, s.attributes.get(AttributeKey.booleanKey("b")))
            assertEquals(7L, s.attributes.get(AttributeKey.longKey("l")))
            assertEquals(3L, s.attributes.get(AttributeKey.longKey("i")))
            assertEquals(1.5, s.attributes.get(AttributeKey.doubleKey("d")))
            assertEquals(listOf("a", "b"), s.attributes.get(AttributeKey.stringArrayKey("list")))
            assertEquals(9L, s.attributes.get(AttributeKey.longKey("late")))
            assertNull(s.attributes.get(AttributeKey.stringKey("n")))
            assertNull(s.attributes.get(AttributeKey.stringKey("skipped")))
            assertEquals(
                "v",
                s.events
                    .single { it.name == "happened" }
                    .attributes
                    .get(AttributeKey.stringKey("k")),
            )
        }

    @Test
    fun `a failing block marks the span as error and rethrows`() =
        suspendTest {
            assertFailsWith<Forbidden> { telemetry.span("denied") { throw Forbidden("no") } }
            val s = span("denied")
            assertEquals(StatusCode.ERROR, s.status.statusCode)
            assertEquals("forbidden", s.attributes.get(AttributeKey.stringKey("error.type")))
            assertTrue(s.events.any { it.name == "exception" })
        }

    @Test
    fun `fail marks the span as error without an exception`() =
        suspendTest {
            telemetry.span("soft") { it.fail("tool returned an error") }
            assertEquals(StatusCode.ERROR, span("soft").status.statusCode)
            assertEquals("tool returned an error", span("soft").status.description)
        }

    @Test
    fun `cancellation is not an error`() =
        suspendTest {
            val started = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.Default) {
                    telemetry.span("cancelled") {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                }
            started.await()
            job.cancelAndJoin()
            val s = span("cancelled")
            assertEquals(StatusCode.UNSET, s.status.statusCode)
            assertTrue(s.hasEnded())
            assertFailsWith<CancellationException> { telemetry.span("cancel inside") { throw CancellationException("stop") } }
            assertEquals(StatusCode.UNSET, span("cancel inside").status.statusCode)
        }

    @Test
    fun `propagation headers carry the current span and trace id matches`() =
        suspendTest {
            assertEquals(emptyMap(), telemetry.propagationHeaders())
            var headers = emptyMap<String, String>()
            var traceId = ""
            telemetry.span("outbound", kind = SpanKind.CLIENT) {
                traceId = it.traceId
                headers = withContext(Dispatchers.IO) { telemetry.propagationHeaders() }
            }
            val s = span("outbound")
            assertEquals(s.traceId, traceId)
            val traceparent = headers.getValue("traceparent")
            assertTrue(traceparent.startsWith("00-${s.traceId}-${s.spanId}-"), traceparent)
            assertEquals(1, traceparent.takeLast(2).toInt(16) and 1, "sampled flag")
        }

    @Test
    fun `a traceparent link attribute becomes a span link`() =
        suspendTest {
            var parent = ""
            telemetry.span("request") { parent = telemetry.propagationHeaders().getValue("traceparent") }
            telemetry.span("background", mapOf(OtelTelemetry.LINK to parent)) { }
            val bg = span("background")
            val req = span("request")
            assertTrue(bg.traceId != req.traceId)
            assertEquals(
                req.spanId,
                bg.links
                    .single()
                    .spanContext.spanId,
            )
            assertNull(bg.attributes.get(AttributeKey.stringKey(OtelTelemetry.LINK)))
        }

    @Test
    fun `a parent attribute of another trace becomes the parent and the current span a link`() =
        suspendTest {
            val remote = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            telemetry.span("request") { telemetry.span("call", mapOf(OtelTelemetry.PARENT to remote)) { telemetry.span("inner") { } } }
            val call = span("call")
            assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", call.traceId)
            assertEquals("00f067aa0ba902b7", call.parentSpanId)
            assertEquals(
                span("request").spanId,
                call.links
                    .single()
                    .spanContext.spanId,
            )
            assertEquals(call.spanId, span("inner").parentSpanId)
            assertNull(call.attributes.get(AttributeKey.stringKey(OtelTelemetry.PARENT)))
        }

    @Test
    fun `a parent attribute of the current trace or an invalid one keeps the current parent`() =
        suspendTest {
            telemetry.span("request") {
                telemetry.span("same", mapOf(OtelTelemetry.PARENT to telemetry.propagationHeaders().getValue("traceparent"))) { }
                telemetry.span("broken", mapOf(OtelTelemetry.PARENT to "garbage")) { }
            }
            for (n in listOf("same", "broken")) {
                assertEquals(span("request").spanId, span(n).parentSpanId)
                assertTrue(span(n).links.isEmpty())
            }
        }

    @Test
    fun `unsampled spans have no trace id and the noop port runs the block`() =
        suspendTest {
            val off = sdk(Sampler.alwaysOff())
            try {
                assertEquals("", OtelTelemetry(off).span("dropped") { it.traceId })
                assertEquals(
                    32,
                    OtelTelemetry(off, keepUnrecordedTraceIds = true)
                        .span("unrecorded") {
                            it.traceId
                        }.length,
                    "with no endpoint a run keeps its trace id",
                )
            } finally {
                off.close()
            }
            assertEquals(
                42,
                Telemetry.noop.span("noop") {
                    assertEquals("", it.traceId)
                    42
                },
            )
            assertEquals(emptyMap(), Telemetry.noop.propagationHeaders())
        }

    @Test
    fun `work launched in another scope with propagate continues the trace`() =
        suspendTest {
            val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
            try {
                telemetry.span("request") {
                    background
                        .launch(telemetry.propagate()) {
                            yield()
                            telemetry.span("background") { }
                        }.join()
                    background.launch { telemetry.span("detached") { } }.join()
                }
            } finally {
                background.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            }
            assertEquals(span("request").spanId, span("background").parentSpanId)
            assertEquals(span("request").traceId, span("background").traceId)
            assertTrue(span("detached").traceId != span("request").traceId, "a scope without propagate starts a new trace")
        }

    @Test
    fun `propagate is empty outside a span and for unsampled spans`() =
        suspendTest {
            assertEquals(kotlin.coroutines.EmptyCoroutineContext, telemetry.propagate())
            assertEquals(kotlin.coroutines.EmptyCoroutineContext, Telemetry.noop.propagate())
            val off = sdk(Sampler.alwaysOff())
            try {
                val t = OtelTelemetry(off)
                assertEquals(kotlin.coroutines.EmptyCoroutineContext, t.span("dropped") { t.propagate() })
            } finally {
                off.close()
            }
        }

    @Test
    fun `published events carry the traceparent of the current span`() =
        suspendTest {
            val got = java.util.concurrent.CopyOnWriteArrayList<DomainEvent>()
            val bus = TracedEventBus(InProcessEventBus().also { b -> b.subscribe { got += it } }, telemetry)
            bus.publish(DomainEvent("outside", null, java.time.Instant.now()))
            telemetry.span("publisher") { bus.publish(DomainEvent("inside", null, java.time.Instant.now())) }
            bus.publish(
                DomainEvent("kept", null, java.time.Instant.now(), traceparent = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"),
            )
            val p = span("publisher")
            assertEquals("", got.single { it.type == "outside" }.traceparent)
            assertEquals("00-${p.traceId}-${p.spanId}", got.single { it.type == "inside" }.traceparent.substringBeforeLast('-'))
            assertEquals(
                "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
                got
                    .single {
                        it.type == "kept"
                    }.traceparent,
                "an event from another replica keeps its parent",
            )
        }

    @Test
    fun `content capture is off unless enabled`() {
        assertEquals(false, telemetry.captureContent)
        assertEquals(true, OtelTelemetry(sdk, captureContent = true).captureContent)
    }

    @Test
    fun `agent runs are sampled even when the ratio drops other traces`() =
        suspendTest {
            val sampled = sdk(MaydaySampler(0.0, agentRuns = true))
            try {
                val t = OtelTelemetry(sampled)
                val run =
                    t.span("invoke_agent Mayday agent") { r ->
                        t.span("chat") { }
                        r.traceId
                    }
                assertTrue(run.isNotEmpty())
                assertEquals("", t.span("GET /api") { it.traceId })
                assertEquals("", OtelTelemetry(sdk(MaydaySampler(0.0, agentRuns = false))).span("invoke_agent x") { it.traceId })
                assertTrue(exporter.finishedSpanItems.any { it.name == "chat" })
            } finally {
                sampled.close()
            }
        }

    @Test
    fun `the OTLP base URL gets the signal path for HTTP only`() {
        assertEquals("http://collector:4318/v1/traces", otlpSignalUrl("http://collector:4318/", true, "traces"))
        assertEquals("http://collector:4318/v1/traces", otlpSignalUrl("http://collector:4318/v1/traces", true, "traces"))
        assertEquals("http://collector:4317", otlpSignalUrl("http://collector:4317", false, "traces"))
    }
}
