package mayday

import mayday.agents.domain.secondary.inmemory.ExtraTools
import mayday.agents.domain.secondary.inmemory.RecordingDispatcher
import mayday.agents.domain.secondary.inmemory.ScriptedLlm
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.organization.domain.secondary.inmemory.RecordingDelegations
import mayday.shared.domain.secondary.inmemory.TestClock
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.annotation.DirtiesContext

/** A test of the Spring Boot application without servers, over the memory store and the in-memory infrastructure. Each test gets a fresh context. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = [
        "mayday.data-dir=none",
        "mayday.secret-key=test-secret",
        "mayday.public-url=http://mayday.test",
        "mayday.audit.sinks=none",
        "spring.grpc.server.port=0",
        "spring.grpc.server.address=127.0.0.1",
        "spring.main.lazy-initialization=true",
    ],
)
@Import(
    ScriptedLlm::class,
    RecordingDispatcher::class,
    RecordingPager::class,
    RecordingSink::class,
    ExtraTools::class,
    TestClock::class,
    RecordingDelegations::class,
    Fixture::class,
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
annotation class ComponentTest
