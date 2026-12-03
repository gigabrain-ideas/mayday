package mayday.shared.domain.secondary.inmemory

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean

/** Spring Boot's OpenTelemetry exports the spans to memory as well. */
@TestConfiguration(proxyBeanMethods = false)
class InMemorySpans {
    @Bean fun inMemorySpanExporter(): InMemorySpanExporter = InMemorySpanExporter.create()
}
